package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.dian.model.CollisionBox
import com.dian.model.CollisionOutcome
import com.dian.model.LayoutPoint
import com.dian.model.LocalCollisionSolver
import com.dian.model.NodeInfo
import com.dian.model.TimelineDirection
import com.dian.model.TimelineDragOutcome
import com.dian.model.TimelineLayout
import com.dian.model.TrackInfo
import com.dian.model.displayGeometry
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private const val STOP_HOLD_MS = 150L
private const val PAUSE_ATTENUATE_START_MS = 80L
private const val TRAILING_SAMPLE_WINDOW_MS = 160L
private const val DECAY_TAU_MS = 55f
private const val MIN_EFFECTIVE_TIME_SEC = 0.045f
private const val MOVE_EPSILON_PX = 0.75f
private const val MILLIS_PER_SECOND = 1000f

private const val MIN_TRIGGER_SPEED_DP_S = 40f
private const val OVERSHOOT_DP_PER_DP_S = 0.075f
private const val MAX_OVERSHOOT_DP = 26f
private const val MINDMAP_DAMPING = 0.52f
private const val MINDMAP_STIFFNESS = 420f
private const val WORLD_VISIBILITY_THRESHOLD = 0.25f

private const val TIMELINE_DAMPING = 0.72f
private const val TIMELINE_STIFFNESS = Spring.StiffnessMediumLow
private const val SCALE_PICKUP_STIFFNESS = 650f
private const val SCALE_SPRING_STIFFNESS = 460f
private const val SCALE_SPRING_DAMPING = 0.62f
private const val SCALE_VISIBILITY_THRESHOLD = 0.001f
internal const val DRAG_PICKUP_SCALE = 1.03f
private const val COLLISION_BACKOFF_STEPS = 4
private const val ZERO_PROJECTION_EPSILON = 1e-4
private const val RELEASE_PIN_CLAMP_EPSILON = 0.5
private const val HALF_FACTOR = 2.0

/**
 * Records recent pointer deltas with monotonic event timestamps and computes a trailing
 * time-decayed effective screen velocity in pixels per second on release.
 */
internal class TrailingDragVelocity {
    private data class Sample(val timeMs: Long, val dtMs: Long, val deltaPx: Offset)

    private val samples = ArrayDeque<Sample>()
    private var lastEventTimeMs = 0L
    private var lastSignificantMoveMs = 0L

    fun reset() {
        samples.clear()
        lastEventTimeMs = 0L
        lastSignificantMoveMs = 0L
    }

    fun record(timeMs: Long, deltaPx: Offset) {
        val dtMs =
            if (lastEventTimeMs == 0L || timeMs <= lastEventTimeMs) DEFAULT_FRAME_MS
            else (timeMs - lastEventTimeMs).coerceAtMost(TRAILING_SAMPLE_WINDOW_MS)
        lastEventTimeMs = maxOf(lastEventTimeMs, timeMs)
        if (deltaPx.getDistance() > MOVE_EPSILON_PX) {
            lastSignificantMoveMs = timeMs
        }
        samples.addLast(Sample(timeMs, dtMs, deltaPx))
        while (
            samples.isNotEmpty() && timeMs - samples.first().timeMs > TRAILING_SAMPLE_WINDOW_MS
        ) {
            samples.removeFirst()
        }
    }

    fun velocityPxPerSec(releaseTimeMs: Long): Offset {
        val tailGapMs = releaseTimeMs - lastSignificantMoveMs
        val pausedTooLong = lastSignificantMoveMs == 0L || tailGapMs >= STOP_HOLD_MS
        if (pausedTooLong || samples.isEmpty()) return Offset.Zero
        var weightedDelta = Offset.Zero
        var weightedTimeSec = 0f
        samples.forEach { sample ->
            val ageMs = (lastEventTimeMs - sample.timeMs).coerceAtLeast(0L)
            if (ageMs < STOP_HOLD_MS) {
                val weight = exp(-ageMs.toFloat() / DECAY_TAU_MS)
                weightedDelta += sample.deltaPx * weight
                weightedTimeSec += (sample.dtMs.toFloat() / MILLIS_PER_SECOND) * weight
            }
        }
        val effectiveSec = maxOf(weightedTimeSec, MIN_EFFECTIVE_TIME_SEC)
        val pauseAttenuation =
            if (tailGapMs <= PAUSE_ATTENUATE_START_MS) 1f
            else
                ((STOP_HOLD_MS - tailGapMs).toFloat() / (STOP_HOLD_MS - PAUSE_ATTENUATE_START_MS))
                    .coerceIn(0f, 1f)
        return (weightedDelta / effectiveSec) * pauseAttenuation
    }

    private companion object {
        const val DEFAULT_FRAME_MS = 16L
    }
}

internal sealed interface DragSettlePlan {
    val nodeId: String
    val baselineToken: String
    val releasePoint: LayoutPoint
    val targetPoint: LayoutPoint
    val targetPoints: Map<String, LayoutPoint>

    sealed interface Spatial : DragSettlePlan {
        val initialVelocityWorld: Offset
    }

    data class Mindmap(
        override val nodeId: String,
        override val baselineToken: String,
        override val releasePoint: LayoutPoint,
        override val targetPoint: LayoutPoint,
        override val targetPoints: Map<String, LayoutPoint>,
        val baselineBoxes: List<CollisionBox>,
        override val initialVelocityWorld: Offset,
        val clampTargetToCollision: Boolean,
    ) : Spatial

    data class Group(
        override val nodeId: String,
        override val baselineToken: String,
        override val targetPoints: Map<String, LayoutPoint>,
        override val initialVelocityWorld: Offset,
    ) : Spatial {
        override val targetPoint = targetPoints.getValue(nodeId)
        override val releasePoint = targetPoint
    }

    data class Timeline(
        override val nodeId: String,
        override val baselineToken: String,
        override val releasePoint: LayoutPoint,
        override val targetPoint: LayoutPoint,
        override val targetPoints: Map<String, LayoutPoint>,
        val startPoints: Map<String, LayoutPoint>,
    ) : DragSettlePlan
}

internal class CommitTracker {
    var active by mutableStateOf(false)
        private set

    var sawAsyncWork by mutableStateOf(false)
        private set

    var baselineToken by mutableStateOf<String?>(null)
        private set

    var resolvedToken by mutableStateOf<String?>(null)
        private set

    var resolved by mutableStateOf(false)
        private set

    var commitChangedScene by mutableStateOf(false)
        private set

    fun begin(token: String) {
        active = true
        sawAsyncWork = false
        baselineToken = token
        resolvedToken = null
        resolved = false
        commitChangedScene = false
    }

    fun onDispatchReturned(stillBusy: Boolean, currentToken: String?) {
        if (!active) return
        when {
            currentToken != null && currentToken != baselineToken -> {
                resolvedToken = currentToken
                resolved = true
                commitChangedScene = true
            }
            stillBusy -> sawAsyncWork = true
            else -> {
                resolvedToken = currentToken
                resolved = true
            }
        }
    }

    fun observe(currentToken: String?, busy: Boolean): CommitUpdate {
        if (!active) return CommitUpdate.IDLE
        if (busy) sawAsyncWork = true
        val tokenChanged = currentToken != null && currentToken != baselineToken
        val workFinished = tokenChanged || (sawAsyncWork && !busy)
        if (!resolved && workFinished) {
            resolved = true
            resolvedToken = currentToken
            commitChangedScene = tokenChanged
        }
        return when {
            resolved && currentToken != resolvedToken -> CommitUpdate.SUPERSEDED
            resolved -> CommitUpdate.RESOLVED
            else -> CommitUpdate.PENDING
        }
    }

    fun clear() {
        active = false
        sawAsyncWork = false
        baselineToken = null
        resolvedToken = null
        resolved = false
        commitChangedScene = false
    }

    enum class CommitUpdate {
        IDLE,
        PENDING,
        RESOLVED,
        SUPERSEDED,
    }
}

/**
 * Coordinates drag release overshoot, per-frame local collision feedback, pickup scale, and commit
 * handoff in the Android UI layer without modifying core persistence or collision contracts.
 */
internal class BoardDragMotion(
    private val viewport: BoardViewport,
    private val scope: CoroutineScope,
    private val onHaptic: (HapticStyle) -> Unit = {},
) {
    private val offsetAnim: Animatable<Offset, AnimationVector2D> =
        Animatable(Offset.Zero, Offset.VectorConverter)
    private val scaleAnim: Animatable<Float, AnimationVector1D> = Animatable(1f)
    private var scaleJob: Job? = null
    private var settleJob: Job? = null
    private var lastValidMindmapPoints: Map<String, LayoutPoint> = emptyMap()

    val commitTracker = CommitTracker()

    var settledVisualDone by mutableStateOf(true)
        private set

    fun onDragHeld(nodeId: String) {
        val switchedNode = viewport.heldNodeId != nodeId
        viewport.heldNodeId = nodeId
        if (switchedNode) {
            onHaptic(HapticStyle.LIGHT_TICK)
            scaleJob?.cancel()
            scaleJob = scope.launch {
                scaleAnim.snapTo(viewport.pickupScale.coerceIn(1f, DRAG_PICKUP_SCALE))
                scaleAnim.animateTo(
                    targetValue = DRAG_PICKUP_SCALE,
                    animationSpec =
                        spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = SCALE_PICKUP_STIFFNESS,
                            visibilityThreshold = SCALE_VISIBILITY_THRESHOLD,
                        ),
                ) {
                    viewport.pickupScale = value
                }
                viewport.pickupScale = DRAG_PICKUP_SCALE
            }
        }
    }

    fun startSettle(plan: DragSettlePlan) {
        settleJob?.cancel()
        scaleJob?.cancel()
        settledVisualDone = false
        lastValidMindmapPoints = plan.targetPoints
        commitTracker.begin(plan.baselineToken)
        viewport.settlingNodeId = plan.nodeId
        viewport.settlePoints = buildInitialSettlePoints(plan)
        val initialDelta =
            Offset(
                (plan.releasePoint.x - plan.targetPoint.x).toFloat(),
                (plan.releasePoint.y - plan.targetPoint.y).toFloat(),
            )
        settleJob = scope.launch {
            try {
                runSettleAnimations(plan, initialDelta)
                settledVisualDone = true
                reconcileSettledState()
            } catch (_: CancellationException) {
                // Interrupted cleanly by user re-grab or external scene change.
            }
        }
    }

    fun takeOverForSameNodeDrag(nodeId: String): LayoutPoint? {
        if (viewport.settlingNodeId != nodeId) return null
        val visual = viewport.settlePoints[nodeId]
        settleJob?.cancel()
        settleJob = null
        settledVisualDone = true
        viewport.draggedSelection = emptySet()
        viewport.settlingNodeId = null
        viewport.settlePoints = emptyMap()
        commitTracker.clear()
        return visual
    }

    fun cancelDragPickup() {
        viewport.draggedSelection = emptySet()
        scaleJob?.cancel()
        viewport.heldNodeId = null
        scaleJob = scope.launch {
            shrinkScaleToRest(Spring.DampingRatioNoBouncy)
        }
    }

    fun finishImmediately() {
        settleJob?.cancel()
        settleJob = null
        scaleJob?.cancel()
        scaleJob = null
        settledVisualDone = true
        viewport.heldNodeId = null
        viewport.draggedSelection = emptySet()
        viewport.settlingNodeId = null
        viewport.settlePoints = emptyMap()
        viewport.pickupScale = 1f
        commitTracker.clear()
    }

    fun onSceneObserved(token: String?, busy: Boolean) {
        when (commitTracker.observe(token, busy)) {
            CommitTracker.CommitUpdate.SUPERSEDED -> finishImmediately()
            CommitTracker.CommitUpdate.RESOLVED -> reconcileSettledState()
            else -> Unit
        }
    }

    private fun reconcileSettledState() {
        if (settledVisualDone && commitTracker.resolved) {
            if (commitTracker.commitChangedScene) onHaptic(HapticStyle.LIGHT_TICK)
            viewport.draggedSelection = emptySet()
            viewport.settlingNodeId = null
            viewport.settlePoints = emptyMap()
            viewport.pickupScale = 1f
            commitTracker.clear()
        }
    }

    private suspend fun shrinkScaleToRest(dampingRatio: Float) {
        val startingScale = viewport.pickupScale.coerceIn(1f, DRAG_PICKUP_SCALE)
        if (startingScale > 1f + SCALE_VISIBILITY_THRESHOLD) {
            scaleAnim.snapTo(startingScale)
            scaleAnim.animateTo(
                targetValue = 1f,
                animationSpec =
                    spring(
                        dampingRatio = dampingRatio,
                        stiffness = SCALE_SPRING_STIFFNESS,
                        visibilityThreshold = SCALE_VISIBILITY_THRESHOLD,
                    ),
            ) {
                viewport.pickupScale = value
            }
        }
        viewport.pickupScale = 1f
    }

    private suspend fun runSettleAnimations(plan: DragSettlePlan, initialDelta: Offset) =
        coroutineScope {
            val offsetJob = launch {
                offsetAnim.snapTo(initialDelta)
                when (plan) {
                    is DragSettlePlan.Spatial -> animateSpatialOffset(plan)
                    is DragSettlePlan.Timeline -> animateTimelineOffset(plan)
                }
            }
            val shrinkJob = launch { shrinkScaleToRest(SCALE_SPRING_DAMPING) }
            offsetJob.join()
            shrinkJob.join()
        }

    private suspend fun animateSpatialOffset(plan: DragSettlePlan.Spatial) {
        offsetAnim.animateTo(
            targetValue = Offset.Zero,
            animationSpec =
                spring(
                    dampingRatio = MINDMAP_DAMPING,
                    stiffness = MINDMAP_STIFFNESS,
                    visibilityThreshold =
                        Offset(WORLD_VISIBILITY_THRESHOLD, WORLD_VISIBILITY_THRESHOLD),
                ),
            initialVelocity = plan.initialVelocityWorld,
        ) {
            val resolved =
                when (plan) {
                    is DragSettlePlan.Group ->
                        plan.targetPoints.mapValues { (_, target) ->
                            LayoutPoint(target.x + value.x, target.y + value.y)
                        }
                    is DragSettlePlan.Mindmap -> {
                        val candidate =
                            LayoutPoint(
                                plan.targetPoint.x + value.x.toDouble(),
                                plan.targetPoint.y + value.y.toDouble(),
                            )
                        solveOvershootFrame(plan, candidate, lastValidMindmapPoints)
                    }
                }
            lastValidMindmapPoints = resolved
            viewport.settlePoints = resolved
        }
        viewport.settlePoints = plan.targetPoints
    }

    private suspend fun animateTimelineOffset(plan: DragSettlePlan.Timeline) {
        offsetAnim.animateTo(
            targetValue = Offset.Zero,
            animationSpec =
                spring(
                    dampingRatio = TIMELINE_DAMPING,
                    stiffness = TIMELINE_STIFFNESS,
                    visibilityThreshold =
                        Offset(WORLD_VISIBILITY_THRESHOLD, WORLD_VISIBILITY_THRESHOLD),
                ),
        ) {
            val progress = computeTimelineProgress(plan, value)
            viewport.settlePoints =
                plan.targetPoints.mapValues { (id, target) ->
                    if (id == plan.nodeId) {
                        LayoutPoint(target.x + value.x.toDouble(), target.y + value.y.toDouble())
                    } else {
                        val start = plan.startPoints[id] ?: target
                        LayoutPoint(
                            start.x + (target.x - start.x) * progress,
                            start.y + (target.y - start.y) * progress,
                        )
                    }
                }
        }
        viewport.settlePoints = plan.targetPoints
    }
}

internal fun buildInitialSettlePoints(plan: DragSettlePlan): Map<String, LayoutPoint> =
    when (plan) {
        is DragSettlePlan.Group -> plan.targetPoints
        is DragSettlePlan.Mindmap -> plan.targetPoints + (plan.nodeId to plan.releasePoint)
        is DragSettlePlan.Timeline -> plan.startPoints + (plan.nodeId to plan.releasePoint)
    }

internal fun computeTimelineProgress(plan: DragSettlePlan.Timeline, remaining: Offset): Double {
    val totalDx = plan.releasePoint.x - plan.targetPoint.x
    val totalDy = plan.releasePoint.y - plan.targetPoint.y
    val totalDist = hypot(totalDx, totalDy)
    return if (totalDist <= ZERO_PROJECTION_EPSILON) 1.0
    else
        (1.0 - hypot(remaining.x.toDouble(), remaining.y.toDouble()) / totalDist).coerceIn(
            0.0,
            1.0,
        )
}

internal data class MindmapSettleRequest(
    val baselineNodes: List<NodeInfo>,
    val baselineToken: String,
    val nodeId: String,
    val releasePoint: LayoutPoint,
    val velocityPxPerSec: Offset,
)

internal fun planMindmapDragSettle(
    request: MindmapSettleRequest,
    density: Float,
    zoom: Float,
    baselineBoxesOverride: List<CollisionBox>? = null,
    baselinePointsOverride: Map<String, LayoutPoint>? = null,
): DragSettlePlan.Mindmap {
    val baselineBoxes = baselineBoxesOverride ?: LocalCollisionSolver.toBoxes(request.baselineNodes)
    val baselineMap =
        baselinePointsOverride ?: request.baselineNodes.associate { it.id to it.point }
    val outcome =
        LocalCollisionSolver.solveDrag(baselineBoxes, request.nodeId, request.releasePoint)
    val (targetPoints, targetPoint, allowOvershoot) =
        when (outcome) {
            is CollisionOutcome.Settled -> {
                val moved = outcome.moved.associate { it.id to it.point }
                val merged = baselineMap + moved
                Triple(merged, merged.getValue(request.nodeId), true)
            }
            is CollisionOutcome.Rejected ->
                Triple(baselineMap, baselineMap.getValue(request.nodeId), false)
        }
    val clampTarget =
        allowOvershoot &&
            hypot(
                targetPoint.x - request.releasePoint.x,
                targetPoint.y - request.releasePoint.y,
            ) <= RELEASE_PIN_CLAMP_EPSILON
    val initialVelocity =
        if (!allowOvershoot) Offset.Zero
        else
            computeOvershootVelocityWorld(
                velocityPxPerSec = request.velocityPxPerSec,
                density = density,
                zoom = zoom,
                rejectionNormal =
                    LayoutPoint(
                        targetPoint.x - request.releasePoint.x,
                        targetPoint.y - request.releasePoint.y,
                    ),
            )
    return DragSettlePlan.Mindmap(
        nodeId = request.nodeId,
        baselineToken = request.baselineToken,
        releasePoint = request.releasePoint,
        targetPoint = targetPoint,
        targetPoints = targetPoints,
        baselineBoxes = baselineBoxes,
        initialVelocityWorld = initialVelocity,
        clampTargetToCollision = clampTarget,
    )
}

internal fun planTimelineFreeChildDragSettle(
    request: MindmapSettleRequest,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    density: Float,
    zoom: Float,
    today: java.time.LocalDate = java.time.LocalDate.now(),
): DragSettlePlan.Mindmap {
    val baselinePoints =
        TimelineLayout.timelinePoints(
            nodes = request.baselineNodes,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
    val baselineBoxes =
        timelineCollisionBoxes(request.baselineNodes, tracks, direction, hiddenNodes, null, today)
    val baselinePlan = planMindmapDragSettle(request, density, zoom, baselineBoxes, baselinePoints)
    val postProjected =
        TimelineLayout.previewFreeChildDrag(
            nodes = request.baselineNodes,
            nodeId = request.nodeId,
            targetOrigin = request.releasePoint,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
    return if (postProjected.isEmpty()) {
        baselinePlan.copy(
            targetPoint = baselinePoints.getValue(request.nodeId),
            targetPoints = baselinePoints,
            initialVelocityWorld = Offset.Zero,
            clampTargetToCollision = false,
        )
    } else {
        val targetPt = postProjected.getValue(request.nodeId)
        val pinnedToRelease =
            hypot(targetPt.x - request.releasePoint.x, targetPt.y - request.releasePoint.y) <=
                RELEASE_PIN_CLAMP_EPSILON
        baselinePlan.copy(
            targetPoint = targetPt,
            targetPoints = postProjected,
            clampTargetToCollision = pinnedToRelease,
        )
    }
}

internal fun planTimelineDragSettle(
    baselineNodes: List<NodeInfo>,
    baselineToken: String,
    nodeId: String,
    releasePoint: LayoutPoint,
    tracks: List<TrackInfo> = emptyList(),
    direction: TimelineDirection? = null,
    hiddenNodes: List<NodeInfo> = emptyList(),
    today: java.time.LocalDate = java.time.LocalDate.now(),
): DragSettlePlan.Timeline {
    val startPoints =
        TimelineLayout.timelinePoints(
            nodes = baselineNodes,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
    val targetPoints =
        resolveTimelineDragTargetPoints(
            baselineNodes = baselineNodes,
            startPoints = startPoints,
            nodeId = nodeId,
            releasePoint = releasePoint,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
    return DragSettlePlan.Timeline(
        nodeId = nodeId,
        baselineToken = baselineToken,
        releasePoint = releasePoint,
        targetPoint = targetPoints.getValue(nodeId),
        targetPoints = targetPoints,
        startPoints = startPoints,
    )
}

private fun resolveTimelineDragTargetPoints(
    baselineNodes: List<NodeInfo>,
    startPoints: Map<String, LayoutPoint>,
    nodeId: String,
    releasePoint: LayoutPoint,
    tracks: List<TrackInfo>,
    direction: TimelineDirection?,
    hiddenNodes: List<NodeInfo>,
    today: java.time.LocalDate,
): Map<String, LayoutPoint> {
    val dragged = baselineNodes.find { it.id == nodeId }
    return if (direction != null && dragged?.parent != null) {
        val boxes = baselineNodes.map { node ->
            CollisionBox(
                node.id,
                startPoints.getValue(node.id),
                node.displayGeometry,
                node.pinned || node.parent == null,
            )
        }
        when (val outcome = LocalCollisionSolver.solveDrag(boxes, nodeId, releasePoint)) {
            is CollisionOutcome.Settled ->
                startPoints + outcome.moved.associate { it.id to it.point }
            is CollisionOutcome.Rejected -> startPoints
        }
    } else {
        val targetNodes =
            when (
                val outcome =
                    TimelineLayout.resolveDrag(
                        nodes = baselineNodes,
                        nodeId = nodeId,
                        targetOrigin = releasePoint,
                        tracks = tracks,
                        direction = direction,
                        hiddenNodes = hiddenNodes,
                        today = today,
                    )
            ) {
                is TimelineDragOutcome.Reorder ->
                    reorderTimelineGroupNodes(
                        baselineNodes,
                        outcome.event,
                        outcome.occurrences,
                        outcome.track,
                    )
                else -> baselineNodes
            }
        TimelineLayout.timelinePoints(
            nodes = targetNodes,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
    }
}

private fun reorderTimelineGroupNodes(
    nodes: List<NodeInfo>,
    event: com.dian.model.EventFields,
    orderedIds: List<String>,
    track: String? = null,
): List<NodeInfo> {
    val byId = nodes.associateBy { it.id }
    val queue = ArrayDeque(orderedIds.mapNotNull { byId[it] })
    return nodes.map { node ->
        val sameTrack = track == null || (node.derivedTrack ?: node.track) == track
        val matchesGroup = node.parent == null && sameTrack && node.event == event
        if (matchesGroup && queue.isNotEmpty()) {
            queue.removeFirst()
        } else {
            node
        }
    }
}

internal fun solveOvershootFrame(
    plan: DragSettlePlan.Mindmap,
    rawCandidate: LayoutPoint,
    fallback: Map<String, LayoutPoint>,
): Map<String, LayoutPoint> {
    val baselineMap = plan.baselineBoxes.associate { it.id to it.origin }
    var candidate = rawCandidate
    for (step in 0..COLLISION_BACKOFF_STEPS) {
        when (
            val outcome = LocalCollisionSolver.solveDrag(plan.baselineBoxes, plan.nodeId, candidate)
        ) {
            is CollisionOutcome.Settled -> {
                val moved = outcome.moved.associate { it.id to it.point }
                val solved = baselineMap + moved
                return if (plan.clampTargetToCollision) solved
                else solved + (plan.nodeId to rawCandidate)
            }
            is CollisionOutcome.Rejected ->
                if (step < COLLISION_BACKOFF_STEPS) {
                    candidate =
                        LayoutPoint(
                            (candidate.x + plan.targetPoint.x) / HALF_FACTOR,
                            (candidate.y + plan.targetPoint.y) / HALF_FACTOR,
                        )
                }
        }
    }
    return if (plan.clampTargetToCollision) fallback else fallback + (plan.nodeId to rawCandidate)
}

internal fun computeOvershootVelocityWorld(
    velocityPxPerSec: Offset,
    density: Float,
    zoom: Float,
    rejectionNormal: LayoutPoint = LayoutPoint(0.0, 0.0),
): Offset {
    val speedPx = velocityPxPerSec.getDistance()
    val speedDp = if (density > 0f && zoom > 0f) speedPx / density else 0f
    val overshootDp =
        if (speedDp.isFinite() && speedDp >= MIN_TRIGGER_SPEED_DP_S) {
            ((speedDp - MIN_TRIGGER_SPEED_DP_S) * OVERSHOOT_DP_PER_DP_S).coerceIn(
                0f,
                MAX_OVERSHOOT_DP,
            )
        } else 0f
    val clampedDir =
        if (overshootDp > 0f) {
            clampAwayFromWall(
                Offset(velocityPxPerSec.x / speedPx, velocityPxPerSec.y / speedPx),
                rejectionNormal,
            )
        } else Offset.Zero
    val dirLength = clampedDir.getDistance()
    return if (dirLength <= FLOAT_DIRECTION_EPSILON) Offset.Zero
    else {
        val unitDir = clampedDir / dirLength
        val overshootWorld = (overshootDp * dirLength) / zoom
        val omegaN = sqrt(MINDMAP_STIFFNESS)
        val damping = MINDMAP_DAMPING
        val ratio = sqrt(1f - damping * damping)
        val peakFactor = exp(-damping * atan2(ratio, damping) / ratio)
        unitDir * (overshootWorld * omegaN / peakFactor)
    }
}

private fun clampAwayFromWall(dir: Offset, pushNormal: LayoutPoint): Offset {
    val normLen = hypot(pushNormal.x, pushNormal.y)
    if (normLen <= ZERO_PROJECTION_EPSILON) return dir
    val nx = (pushNormal.x / normLen).toFloat()
    val ny = (pushNormal.y / normLen).toFloat()
    val dot = dir.x * nx + dir.y * ny
    return if (dot < 0f) Offset(dir.x - dot * nx, dir.y - dot * ny) else dir
}

private const val FLOAT_DIRECTION_EPSILON = 0.05f
