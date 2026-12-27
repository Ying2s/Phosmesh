package com.dian.app

import android.os.SystemClock
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.Color
import com.dian.model.LayoutPoint
import com.dian.model.NodeGeometry
import com.dian.model.Scene
import com.dian.model.ShapeGeometry
import com.dian.model.WorkspaceScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

internal const val MAX_E2_CHILDREN = 3
internal const val MAX_E2_CONCURRENT = 4
internal const val MAX_E3_PARTICLES = 60
internal const val E3_PARTICLES_PER_NODE = 12
internal const val MAX_E5_DESCENDANTS = 16
internal const val MAX_E6_NODES = 32
internal const val MAX_E8_EDGES = 4

internal data class NodeMotionVisual(
    val offsetWorldX: Float = 0f,
    val offsetWorldY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val alpha: Float = 1f,
)

internal data class CapturedNodeSnap(
    val id: String,
    val parentId: String?,
    val center: LayoutPoint,
    val dimensions: NodeGeometry,
    val color: Color,
)

internal data class DebrisParticle(
    val startWorldX: Float,
    val startWorldY: Float,
    val velocityWorldX: Float,
    val velocityWorldY: Float,
    val radiusDp: Float,
    val color: Color,
)

internal data class DebrisBurst(
    val id: String,
    val particles: List<DebrisParticle>,
    val progress: Float,
)

internal data class CollapseGhost(
    val id: String,
    val snap: CapturedNodeSnap,
    val toCenter: LayoutPoint,
    val progress: Float,
)

internal data class PendingChildSplitIntent(
    val workspaceId: String,
    val canvasId: String,
    val parentId: String?,
    val baselineToken: String,
    val baselineNodeIds: Set<String>,
    val armedAtMs: Long,
    var sawBusy: Boolean = false,
)

internal data class PendingCollapseIntent(
    val workspaceId: String,
    val canvasId: String,
    val parentId: String,
    val wasCollapsed: Boolean,
    val parentCenter: LayoutPoint,
    val baselineToken: String,
    val baselineVisibleIds: Set<String>,
    val capturedDescendants: List<CapturedNodeSnap>,
    val armedAtMs: Long,
)

internal data class PendingArrangeIntent(
    val workspaceId: String,
    val canvasId: String,
    val baselineToken: String,
    val oldPoints: Map<String, LayoutPoint>,
    val armedAtMs: Long,
    var sawRunning: Boolean = false,
)

internal data class PendingEdgeLinkIntent(
    val workspaceId: String,
    val canvasId: String,
    val baselineToken: String,
    val baselineRelationIds: Set<String>,
    val armedAtMs: Long,
)

internal data class PendingDeletionIntent(
    val workspaceId: String,
    val canvasId: String,
    val baselineToken: String,
    val capturedVisible: List<CapturedNodeSnap>,
    val armedAtMs: Long,
)

internal class ExtrasIntentState {
    var pendingChildSplit: PendingChildSplitIntent? = null
    var pendingCollapse: PendingCollapseIntent? = null
    var pendingArrange: PendingArrangeIntent? = null
    var pendingEdgeLink: PendingEdgeLinkIntent? = null
    var pendingDeletion: PendingDeletionIntent? = null
    var pendingJumpTargetId: String? = null
    var lastTempFocusToken: String? = null
    var lastTempFocusCanvas: String? = null
}

internal class CanvasMotionExtrasHost {
    val activeNodeMotions = mutableStateMapOf<String, NodeMotionVisual>()
    val debrisBursts = mutableStateListOf<DebrisBurst>()
    val collapseGhosts = mutableStateListOf<CollapseGhost>()
    val jumpPulses = mutableStateMapOf<String, Float>()
    val edgeTrims = mutableStateMapOf<String, Float>()

    val positionJobs = LinkedHashMap<String, Job>()
    val overlayJobs = LinkedHashMap<String, Job>()
    val pulseJobs = LinkedHashMap<String, Job>()
    val edgeJobs = LinkedHashMap<String, Job>()
    val intents = ExtrasIntentState()
    private var latestPoints: Map<String, LayoutPoint> = emptyMap()
    private var latestViewport: BoardViewport? = null

    fun armChildCreation(scene: Scene, parentId: String?) {
        val canvasId = scene.canvas ?: return
        val existing = intents.pendingChildSplit
        val keepExisting =
            existing != null &&
                existing.workspaceId == scene.workspace &&
                existing.canvasId == canvasId &&
                existing.parentId == parentId &&
                existing.baselineToken == scene.token
        if (!keepExisting) {
            intents.pendingChildSplit =
                PendingChildSplitIntent(
                    scene.workspace,
                    canvasId,
                    parentId,
                    scene.token,
                    scene.nodes.mapTo(HashSet()) { it.id },
                    SystemClock.elapsedRealtime(),
                )
        }
    }

    fun armToggleCollapse(
        scene: Scene,
        parentId: String,
        points: Map<String, LayoutPoint> = latestPoints,
    ) {
        val canvasId = scene.canvas ?: return
        val parent = scene.nodes.find { it.id == parentId } ?: return
        val parentCenter =
            (points[parentId] ?: parent.point).let { ShapeGeometry(it, parent.dimensions).center }
        val children =
            if (parent.collapsed) emptyList() else scene.visibleBranchDescendants(parentId)
        intents.pendingCollapse =
            PendingCollapseIntent(
                workspaceId = scene.workspace,
                canvasId = canvasId,
                parentId = parentId,
                wasCollapsed = parent.collapsed,
                parentCenter = parentCenter,
                baselineToken = scene.token,
                baselineVisibleIds = scene.nodes.mapTo(HashSet()) { it.id },
                capturedDescendants =
                    children.map { snapshotNode(it, points[it.id] ?: it.point, scene) },
                armedAtMs = SystemClock.elapsedRealtime(),
            )
    }

    fun armArrange(scene: Scene, points: Map<String, LayoutPoint> = latestPoints) {
        val canvasId = scene.canvas ?: return
        intents.pendingArrange =
            PendingArrangeIntent(
                scene.workspace,
                canvasId,
                scene.token,
                points.toMap(),
                SystemClock.elapsedRealtime(),
            )
    }

    fun armEdgeLink(scene: Scene) {
        val canvasId = scene.canvas ?: return
        intents.pendingEdgeLink =
            PendingEdgeLinkIntent(
                scene.workspace,
                canvasId,
                scene.token,
                scene.relations.mapTo(HashSet()) { it.id },
                SystemClock.elapsedRealtime(),
            )
    }

    fun armRecycleDeletion(scene: Scene, viewport: BoardViewport? = latestViewport) {
        val canvasId = scene.canvas ?: return
        val activeViewport = viewport ?: return
        val captured =
            scene.nodes
                .filter { it.id !in scene.unsupportedCoordinates }
                .mapNotNull { node ->
                    val origin = latestPoints[node.id] ?: node.point
                    val geom = ShapeGeometry(origin, node.dimensions)
                    if (!isWorldRectInViewport(geom, activeViewport, 0f)) null
                    else snapshotNode(node, origin, scene)
                }
        if (captured.isNotEmpty()) {
            intents.pendingDeletion =
                PendingDeletionIntent(
                    scene.workspace,
                    canvasId,
                    scene.token,
                    captured,
                    SystemClock.elapsedRealtime(),
                )
        }
    }

    fun armJumpHighlight(occurrenceId: String?) {
        intents.pendingJumpTargetId = occurrenceId
    }

    fun disarmAll() {
        intents.pendingChildSplit = null
        intents.pendingCollapse = null
        intents.pendingArrange = null
        intents.pendingEdgeLink = null
        intents.pendingJumpTargetId = null
    }

    fun snapPositionMotions() {
        positionJobs.values.forEach { it.cancel() }
        positionJobs.clear()
        overlayJobs.values.forEach { it.cancel() }
        overlayJobs.clear()
        collapseGhosts.clear()
        activeNodeMotions.keys.toList().forEach { id ->
            val current = activeNodeMotions[id]
            if (current != null && (current.offsetWorldX != 0f || current.offsetWorldY != 0f)) {
                activeNodeMotions.remove(id)
            }
        }
    }

    fun clearAll() {
        snapPositionMotions()
        pulseJobs.values.forEach { it.cancel() }
        pulseJobs.clear()
        edgeJobs.values.forEach { it.cancel() }
        edgeJobs.clear()
        activeNodeMotions.clear()
        debrisBursts.clear()
        jumpPulses.clear()
        edgeTrims.clear()
        intents.pendingDeletion = null
        latestPoints = emptyMap()
        latestViewport = null
        disarmAll()
    }

    fun observeExtras(
        screen: WorkspaceScreen,
        scene: Scene,
        viewport: BoardViewport,
        points: Map<String, LayoutPoint>,
        scope: CoroutineScope,
    ) {
        latestPoints = points
        latestViewport = viewport
        val now = SystemClock.elapsedRealtime()
        autoArmAndEvaluateChildSplit(screen, scene, points, this, scope, now)
        evaluateCollapse(scene, points, this, scope, now)
        evaluateArrange(screen, scene, viewport, points, this, scope, now)
        evaluateEdgeLink(scene, this, scope, now)
        evaluateDeletionDebris(screen, scene, this, scope, now)
        evaluateJumpPulse(scene, this, scope)
    }
}
