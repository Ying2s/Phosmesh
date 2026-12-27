package com.dian.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.toColorInt
import com.dian.model.CanvasTool
import com.dian.model.LayoutPoint
import com.dian.model.LayoutStatus
import com.dian.model.NodeInfo
import com.dian.model.Scene
import com.dian.model.ShapeGeometry
import com.dian.model.WorkspaceScreen
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope

private const val E6_VIEWPORT_MARGIN_DP = 100f
private const val E6_MOVE_EPSILON_WORLD = 1.0
private const val EXTRAS_INTENT_AGE_MS = 10_000L
private const val FALLBACK_CARD_COLOR = 0xFF8BB8A8
private const val GOLDEN_ANGLE_RAD = 2.3999632
private const val DEBRIS_BASE_SPEED_DP = 52f
private const val DEBRIS_SPEED_SPAN_DP = 44f
private const val DEBRIS_MIN_RADIUS_DP = 2.6f
private const val DEBRIS_RADIUS_STEP_DP = 0.35f
private const val DEBRIS_STEP_COUNT = 4
private const val DEBRIS_SPREAD_FRACTION = 0.25f
private const val FULL_CIRCLE_RADIANS = 2.0 * PI

internal fun autoArmAndEvaluateChildSplit(
    screen: WorkspaceScreen,
    scene: Scene,
    points: Map<String, LayoutPoint>,
    host: CanvasMotionExtrasHost,
    scope: CoroutineScope,
    now: Long,
) {
    autoArmChildQueue(screen, scene, host, now)
    val intent = host.intents.pendingChildSplit ?: return
    val valid =
        now - intent.armedAtMs <= EXTRAS_INTENT_AGE_MS &&
            scene.workspace == intent.workspaceId &&
            scene.canvas == intent.canvasId
    when {
        !valid -> host.intents.pendingChildSplit = null
        scene.token != intent.baselineToken -> {
            val added = scene.nodes.filter { it.parent != null && it.id !in intent.baselineNodeIds }
            if (added.isNotEmpty()) {
                if (added.size <= MAX_E2_CHILDREN) {
                    launchChildSplitAnimations(scope, scene, points, added, host)
                }
                host.intents.pendingChildSplit = null
            } else {
                intent.sawBusy = intent.sawBusy || screen.busy || screen.creatingPoint != null
            }
        }
        intent.sawBusy && !screen.busy && screen.creatingPoint == null ->
            host.intents.pendingChildSplit = null
    }
}

private fun autoArmChildQueue(
    screen: WorkspaceScreen,
    scene: Scene,
    host: CanvasMotionExtrasHost,
    now: Long,
) {
    val creating = screen.creatingPoint
    val canvasId = scene.canvas
    val shouldArm =
        screen.activeTool == CanvasTool.CHILD &&
            creating?.parent != null &&
            host.intents.pendingChildSplit == null &&
            canvasId != null
    if (shouldArm) {
        host.intents.pendingChildSplit =
            PendingChildSplitIntent(
                scene.workspace,
                canvasId,
                creating.parent,
                scene.token,
                scene.nodes.mapTo(HashSet()) { it.id },
                now,
                sawBusy = true,
            )
    }
}

internal fun evaluateCollapse(
    scene: Scene,
    points: Map<String, LayoutPoint>,
    host: CanvasMotionExtrasHost,
    scope: CoroutineScope,
    now: Long,
) {
    val intent = host.intents.pendingCollapse ?: return
    val valid =
        now - intent.armedAtMs <= EXTRAS_INTENT_AGE_MS &&
            scene.workspace == intent.workspaceId &&
            scene.canvas == intent.canvasId
    if (!valid) {
        host.intents.pendingCollapse = null
    } else if (scene.token != intent.baselineToken) {
        host.intents.pendingCollapse = null
        val branchChanged =
            scene.nodes.any { it.id == intent.parentId && it.collapsed != intent.wasCollapsed }
        if (!branchChanged) return
        if (intent.wasCollapsed) {
            val revealed =
                scene.visibleBranchDescendants(intent.parentId).filter {
                    it.id !in intent.baselineVisibleIds
                }
            if (revealed.size in 1..MAX_E5_DESCENDANTS) {
                launchExpandAnimations(scope, intent.parentCenter, revealed, points, host)
            }
        } else {
            val liveIds = scene.nodes.mapTo(HashSet()) { it.id }
            val collapsed = intent.capturedDescendants.filter { it.id !in liveIds }
            if (collapsed.size in 1..MAX_E5_DESCENDANTS) {
                launchCollapseGhostAnimations(scope, collapsed, intent.parentCenter, host)
            }
        }
    }
}

internal fun evaluateArrange(
    screen: WorkspaceScreen,
    scene: Scene,
    viewport: BoardViewport,
    points: Map<String, LayoutPoint>,
    host: CanvasMotionExtrasHost,
    scope: CoroutineScope,
    now: Long,
) {
    val intent = host.intents.pendingArrange ?: return
    val valid =
        now - intent.armedAtMs <= EXTRAS_INTENT_AGE_MS &&
            scene.workspace == intent.workspaceId &&
            scene.canvas == intent.canvasId
    if (!valid) {
        host.intents.pendingArrange = null
    } else if (screen.layoutStatus == LayoutStatus.RUNNING) {
        intent.sawRunning = true
    } else if (scene.token != intent.baselineToken) {
        host.intents.pendingArrange = null
        val movedVisible =
            scene.nodes.mapNotNull { node ->
                val oldPt = intent.oldPoints[node.id] ?: return@mapNotNull null
                val newPt = points[node.id] ?: return@mapNotNull null
                val visible =
                    isWorldRectInViewport(
                        ShapeGeometry(newPt, node.dimensions),
                        viewport,
                        E6_VIEWPORT_MARGIN_DP,
                    )
                if (
                    visible && hypot(newPt.x - oldPt.x, newPt.y - oldPt.y) > E6_MOVE_EPSILON_WORLD
                ) {
                    node.id to Offset((oldPt.x - newPt.x).toFloat(), (oldPt.y - newPt.y).toFloat())
                } else null
            }
        if (movedVisible.size in 1..MAX_E6_NODES) {
            launchArrangeGlideAnimations(scope, movedVisible, host)
        }
    } else if (intent.sawRunning && !screen.busy) {
        host.intents.pendingArrange = null
    }
}

internal fun evaluateEdgeLink(
    scene: Scene,
    host: CanvasMotionExtrasHost,
    scope: CoroutineScope,
    now: Long,
) {
    val intent = host.intents.pendingEdgeLink ?: return
    val valid =
        now - intent.armedAtMs <= EXTRAS_INTENT_AGE_MS &&
            scene.workspace == intent.workspaceId &&
            scene.canvas == intent.canvasId
    if (!valid) {
        host.intents.pendingEdgeLink = null
    } else if (scene.token != intent.baselineToken) {
        host.intents.pendingEdgeLink = null
        val added = scene.relations.filter { it.id !in intent.baselineRelationIds }
        if (added.size in 1..MAX_E8_EDGES) {
            launchEdgeGrowthAnimations(scope, added, host)
        }
    }
}

internal fun evaluateDeletionDebris(
    screen: WorkspaceScreen,
    scene: Scene,
    host: CanvasMotionExtrasHost,
    scope: CoroutineScope,
    now: Long,
) {
    val intent = host.intents.pendingDeletion ?: return
    val valid =
        now - intent.armedAtMs <= EXTRAS_INTENT_AGE_MS &&
            scene.workspace == intent.workspaceId &&
            scene.canvas == intent.canvasId
    if (!valid) {
        host.intents.pendingDeletion = null
        return
    }
    val returnedToBoard =
        !screen.recycleOverlay &&
            screen.recycleReview == null &&
            scene.token != intent.baselineToken
    if (returnedToBoard) {
        host.intents.pendingDeletion = null
        val liveIds = scene.nodes.mapTo(HashSet()) { it.id }
        val removed = intent.capturedVisible.filter { it.id !in liveIds }
        if (removed.isNotEmpty()) {
            val activeCount = host.debrisBursts.sumOf { it.particles.size }
            val remaining = (MAX_E3_PARTICLES - activeCount).coerceAtLeast(0)
            val particles = buildDebrisParticles(removed, remaining)
            if (particles.isNotEmpty()) launchDebrisBurstAnimation(scope, particles, host)
        }
    }
}

internal fun evaluateJumpPulse(scene: Scene, host: CanvasMotionExtrasHost, scope: CoroutineScope) {
    val armed = host.intents.pendingJumpTargetId
    if (armed != null && scene.nodes.any { it.id == armed }) {
        host.intents.pendingJumpTargetId = null
        launchJumpPulseAnimation(scope, armed, host)
    } else if (armed != null) {
        host.intents.pendingJumpTargetId = null
    }
    val tempId = scene.temporaryFocus
    val sameCanvas = host.intents.lastTempFocusCanvas == scene.canvas
    val tempKey = if (tempId != null) "${scene.token}:$tempId" else null
    if (sameCanvas && tempId != null && tempKey != host.intents.lastTempFocusToken) {
        if (scene.nodes.any { it.id == tempId }) launchJumpPulseAnimation(scope, tempId, host)
    }
    host.intents.lastTempFocusCanvas = scene.canvas
    host.intents.lastTempFocusToken = tempKey
}

internal fun Scene.visibleBranchDescendants(rootId: String): List<NodeInfo> {
    val byParent = nodes.groupBy { it.parent }
    val result = ArrayList<NodeInfo>()
    val queue = ArrayDeque<String>().apply { add(rootId) }
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        byParent[current].orEmpty().forEach { child ->
            if (child.id !in unsupportedCoordinates) result.add(child)
            if (result.size > MAX_E5_DESCENDANTS) return result
            queue.addLast(child.id)
        }
    }
    return result
}

internal fun snapshotNode(node: NodeInfo, origin: LayoutPoint, scene: Scene): CapturedNodeSnap {
    val geom = ShapeGeometry(origin, node.dimensions)
    val hex = scene.modules[node.module]?.color
    val parsedColor =
        hex?.let { runCatching { Color(it.toColorInt()) }.getOrNull() }
            ?: Color(FALLBACK_CARD_COLOR)
    return CapturedNodeSnap(
        id = node.id,
        parentId = node.parent,
        center = geom.center,
        dimensions = node.dimensions,
        color = parsedColor,
    )
}

internal fun isWorldRectInViewport(
    geom: ShapeGeometry,
    viewport: BoardViewport,
    marginDp: Float,
): Boolean {
    if (viewport.size.width <= 0 || viewport.size.height <= 0) return false
    val tl = viewport.project(LayoutPoint(geom.minX, geom.minY))
    val br = viewport.project(LayoutPoint(geom.maxX, geom.maxY))
    val marginPx = marginDp * viewport.density
    val rightEdge = viewport.size.width.toFloat() + marginPx
    val bottomEdge = viewport.size.height.toFloat() + marginPx
    return br.x >= -marginPx && tl.x <= rightEdge && br.y >= -marginPx && tl.y <= bottomEdge
}

private fun buildDebrisParticles(
    removed: List<CapturedNodeSnap>,
    budget: Int,
): List<DebrisParticle> {
    if (budget <= 0) return emptyList()
    val particles = ArrayList<DebrisParticle>(budget)
    var remaining = budget
    removed.forEach { snap ->
        val count = minOf(E3_PARTICLES_PER_NODE, remaining)
        for (i in 0 until count) {
            val angle = GOLDEN_ANGLE_RAD * i + (snap.id.hashCode() % DEBRIS_STEP_COUNT)
            val speed = DEBRIS_BASE_SPEED_DP + ((i * DEBRIS_SPEED_SPAN_DP) / count)
            val radius = DEBRIS_MIN_RADIUS_DP + (i % DEBRIS_STEP_COUNT) * DEBRIS_RADIUS_STEP_DP
            val startX =
                snap.center.x.toFloat() +
                    (cos(angle) * snap.dimensions.width * DEBRIS_SPREAD_FRACTION).toFloat()
            val startY =
                snap.center.y.toFloat() +
                    (sin(angle) * snap.dimensions.height * DEBRIS_SPREAD_FRACTION).toFloat()
            val velX = (cos(angle % FULL_CIRCLE_RADIANS) * speed).toFloat()
            val velY = (sin(angle % FULL_CIRCLE_RADIANS) * speed).toFloat()
            particles.add(DebrisParticle(startX, startY, velX, velY, radius, snap.color))
            remaining -= 1
        }
    }
    return particles
}
