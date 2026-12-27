package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.util.lerp
import com.dian.model.LayoutPoint
import com.dian.model.NamedLink
import com.dian.model.NodeInfo
import com.dian.model.Scene
import com.dian.model.ShapeGeometry
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val E2_START_SCALE = 0.35f
private const val E2_DAMPING = 0.58f
private const val E2_STIFFNESS = 400f
private const val E2_ALPHA_MS = 90
private const val E2_RECOIL_DEPTH = 0.04f
private const val E2_RECOIL_MS = 220
private const val E2_LIFETIME_MS = 500L

private const val E5_EXPAND_START_SCALE = 0.65f
private const val E5_EXPAND_MS = 260
private const val E5_COLLAPSE_MS = 240
private const val E5_STAGGER_MS = 16L
private const val E5_LIFETIME_MS = 380L

private const val E6_STIFFNESS = 380f
private const val E6_LIFETIME_MS = 380L

private const val E3_DURATION_MS = 420
private const val E3_LIFETIME_MS = 480L

private const val E7_DURATION_MS = 420
private const val E7_LIFETIME_MS = 450L

private const val E8_DURATION_MS = 320
private const val E8_LIFETIME_MS = 380L
private const val E8_DEST_BOUNCE = 0.08f
private const val MOTION_SCALE_MIN_TIMEOUT_MS = 16L

internal fun launchChildSplitAnimations(
    scope: CoroutineScope,
    scene: Scene,
    points: Map<String, LayoutPoint>,
    addedChildren: List<NodeInfo>,
    host: CanvasMotionExtrasHost,
) {
    addedChildren
        .mapNotNull { it.parent }
        .distinct()
        .forEach { parentId ->
            host.positionJobs.remove(parentId)?.cancel()
            host.positionJobs[parentId] = scope.launch {
                try {
                    runScaledTimeout(E2_LIFETIME_MS) {
                        Animatable(0f).animateTo(
                            1f,
                            tween(E2_RECOIL_MS, easing = FastOutSlowInEasing),
                        ) {
                            val s = 1f - E2_RECOIL_DEPTH * sin(value * PI).toFloat()
                            host.activeNodeMotions[parentId] =
                                NodeMotionVisual(scaleX = s, scaleY = s)
                        }
                    }
                } finally {
                    host.activeNodeMotions.remove(parentId)
                    host.positionJobs.remove(parentId)
                }
            }
        }
    addedChildren.take(MAX_E2_CONCURRENT).forEach { child ->
        launchSingleChildSplit(scope, scene, points, child, host)
    }
}

private fun launchSingleChildSplit(
    scope: CoroutineScope,
    scene: Scene,
    points: Map<String, LayoutPoint>,
    child: NodeInfo,
    host: CanvasMotionExtrasHost,
) {
    val parent = scene.nodes.find { it.id == child.parent }
    val pCenter = parent?.let { ShapeGeometry(points[it.id] ?: it.point, it.dimensions).center }
    val cCenter = ShapeGeometry(points[child.id] ?: child.point, child.dimensions).center
    val startDx = ((pCenter?.x ?: cCenter.x) - cCenter.x).toFloat()
    val startDy = ((pCenter?.y ?: cCenter.y) - cCenter.y).toFloat()
    host.positionJobs.remove(child.id)?.cancel()
    host.positionJobs[child.id] = scope.launch {
        try {
            runScaledTimeout(E2_LIFETIME_MS) {
                coroutineScope {
                    val progress = Animatable(0f)
                    val alpha = Animatable(0f)
                    launch {
                        alpha.animateTo(1f, tween(E2_ALPHA_MS, easing = LinearOutSlowInEasing)) {
                            val p = progress.value
                            val s = lerp(E2_START_SCALE, 1f, p.coerceAtLeast(0f))
                            host.activeNodeMotions[child.id] =
                                NodeMotionVisual(
                                    startDx * (1f - p),
                                    startDy * (1f - p),
                                    s,
                                    s,
                                    value,
                                )
                        }
                    }
                    progress.animateTo(1f, spring(E2_DAMPING, E2_STIFFNESS)) {
                        val s = lerp(E2_START_SCALE, 1f, value.coerceAtLeast(0f))
                        host.activeNodeMotions[child.id] =
                            NodeMotionVisual(
                                startDx * (1f - value),
                                startDy * (1f - value),
                                s,
                                s,
                                alpha.value,
                            )
                    }
                }
            }
        } finally {
            host.activeNodeMotions.remove(child.id)
            host.positionJobs.remove(child.id)
        }
    }
}

internal fun launchExpandAnimations(
    scope: CoroutineScope,
    parentCenter: LayoutPoint,
    revealed: List<NodeInfo>,
    points: Map<String, LayoutPoint>,
    host: CanvasMotionExtrasHost,
) {
    revealed.forEachIndexed { index, child ->
        val cCenter = ShapeGeometry(points[child.id] ?: child.point, child.dimensions).center
        val startDx = (parentCenter.x - cCenter.x).toFloat()
        val startDy = (parentCenter.y - cCenter.y).toFloat()
        host.positionJobs.remove(child.id)?.cancel()
        host.positionJobs[child.id] = scope.launch {
            try {
                runScaledTimeout(E5_LIFETIME_MS) { scaleFactor ->
                    host.activeNodeMotions[child.id] =
                        NodeMotionVisual(
                            startDx,
                            startDy,
                            E5_EXPAND_START_SCALE,
                            E5_EXPAND_START_SCALE,
                            0f,
                        )
                    if (index > 0) delay((index * E5_STAGGER_MS * scaleFactor).toLong())
                    Animatable(0f).animateTo(
                        1f,
                        tween(E5_EXPAND_MS, easing = FastOutSlowInEasing),
                    ) {
                        val s = lerp(E5_EXPAND_START_SCALE, 1f, value)
                        host.activeNodeMotions[child.id] =
                            NodeMotionVisual(
                                startDx * (1f - value),
                                startDy * (1f - value),
                                s,
                                s,
                                value,
                            )
                    }
                }
            } finally {
                host.activeNodeMotions.remove(child.id)
                host.positionJobs.remove(child.id)
            }
        }
    }
}

internal fun launchCollapseGhostAnimations(
    scope: CoroutineScope,
    collapsed: List<CapturedNodeSnap>,
    parentCenter: LayoutPoint,
    host: CanvasMotionExtrasHost,
) {
    val batchId = UUID.randomUUID().toString()
    host.overlayJobs[batchId] = scope.launch {
        val ids = collapsed.map { "$batchId:${it.id}" }
        try {
            runScaledTimeout(E5_LIFETIME_MS) {
                fun recordGhosts(progress: Float) {
                    host.collapseGhosts.removeAll { it.id in ids }
                    collapsed.forEach { snap ->
                        host.collapseGhosts.add(
                            CollapseGhost("$batchId:${snap.id}", snap, parentCenter, progress)
                        )
                    }
                }
                recordGhosts(0f)
                Animatable(0f).animateTo(1f, tween(E5_COLLAPSE_MS, easing = FastOutSlowInEasing)) {
                    recordGhosts(value)
                }
            }
        } finally {
            host.collapseGhosts.removeAll { it.id in ids }
            host.overlayJobs.remove(batchId)
        }
    }
}

internal fun launchArrangeGlideAnimations(
    scope: CoroutineScope,
    moved: List<Pair<String, Offset>>,
    host: CanvasMotionExtrasHost,
) {
    val jobId = "arrange:${UUID.randomUUID()}"
    val nodeIds = moved.map { it.first }.toSet()
    nodeIds.forEach { host.positionJobs.remove(it)?.cancel() }
    val job = scope.launch {
        try {
            runScaledTimeout(E6_LIFETIME_MS) {
                Animatable(0f).animateTo(
                    1f,
                    spring(Spring.DampingRatioNoBouncy, E6_STIFFNESS),
                ) {
                    val remain = 1f - value
                    moved.forEach { (id, offset) ->
                        host.activeNodeMotions[id] =
                            NodeMotionVisual(offset.x * remain, offset.y * remain)
                    }
                }
            }
        } finally {
            nodeIds.forEach {
                host.activeNodeMotions.remove(it)
                host.positionJobs.remove(it)
            }
        }
    }
    nodeIds.forEach { host.positionJobs[it] = job }
    host.overlayJobs[jobId] = scope.launch {
        try {
            job.join()
        } finally {
            host.overlayJobs.remove(jobId)
        }
    }
}

internal fun launchDebrisBurstAnimation(
    scope: CoroutineScope,
    particles: List<DebrisParticle>,
    host: CanvasMotionExtrasHost,
) {
    val burstId = UUID.randomUUID().toString()
    host.overlayJobs[burstId] = scope.launch {
        try {
            runScaledTimeout(E3_LIFETIME_MS) {
                Animatable(0f).animateTo(
                    1f,
                    tween(E3_DURATION_MS, easing = LinearOutSlowInEasing),
                ) {
                    host.debrisBursts.removeAll { it.id == burstId }
                    host.debrisBursts.add(DebrisBurst(burstId, particles, value))
                }
            }
        } finally {
            host.debrisBursts.removeAll { it.id == burstId }
            host.overlayJobs.remove(burstId)
        }
    }
}

internal fun launchJumpPulseAnimation(
    scope: CoroutineScope,
    nodeId: String,
    host: CanvasMotionExtrasHost,
) {
    host.pulseJobs.remove(nodeId)?.cancel()
    host.pulseJobs[nodeId] = scope.launch {
        try {
            runScaledTimeout(E7_LIFETIME_MS) {
                Animatable(0f).animateTo(1f, tween(E7_DURATION_MS, easing = FastOutSlowInEasing)) {
                    host.jumpPulses[nodeId] = value
                }
            }
        } finally {
            host.jumpPulses.remove(nodeId)
            host.pulseJobs.remove(nodeId)
        }
    }
}

internal fun launchEdgeGrowthAnimations(
    scope: CoroutineScope,
    relations: List<NamedLink>,
    host: CanvasMotionExtrasHost,
) {
    relations.forEach { rel ->
        host.edgeJobs.remove(rel.id)?.cancel()
        host.edgeJobs[rel.id] = scope.launch {
            try {
                runScaledTimeout(E8_LIFETIME_MS) {
                    Animatable(0f).animateTo(
                        1f,
                        tween(E8_DURATION_MS, easing = FastOutSlowInEasing),
                    ) {
                        host.edgeTrims[rel.id] = value
                        val bounce = 1f + E8_DEST_BOUNCE * sin(value * PI).toFloat()
                        host.activeNodeMotions[rel.edge.to] =
                            NodeMotionVisual(scaleX = bounce, scaleY = bounce)
                    }
                }
            } finally {
                host.edgeTrims.remove(rel.id)
                host.activeNodeMotions.remove(rel.edge.to)
                host.edgeJobs.remove(rel.id)
            }
        }
    }
}

internal fun triggerRulerJump(
    scope: CoroutineScope,
    motion: CanvasMotionCoordinator,
    occurrenceId: String?,
    jumpAction: () -> Unit,
) {
    occurrenceId?.let { launchJumpPulseAnimation(scope, it, motion.extras) }
    jumpAction()
}

private suspend fun runScaledTimeout(baseMs: Long, block: suspend (Float) -> Unit) {
    val scaleFactor = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
    val timeoutMs = (baseMs * scaleFactor).toLong().coerceAtLeast(MOTION_SCALE_MIN_TIMEOUT_MS)
    withTimeoutOrNull(timeoutMs) { block(scaleFactor) }
}
