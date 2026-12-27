package com.dian.app

import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import com.dian.model.LayoutPoint
import com.dian.model.Scene
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

private const val E1_MAX_BATCH_NODES = 3
private const val E1_MAX_CONCURRENT = 3
private const val E4_MAX_CONCURRENT = 4
private const val INTENT_MAX_AGE_MS = 10_000L

internal data class NodePopVisual(val scaleX: Float, val scaleY: Float, val alpha: Float)

internal data class ScheduleCelebrationVisual(
    val progress: Float,
    val completedStatus: ScheduleStatus,
)

internal data class PendingCreationIntent(
    val workspaceId: String,
    val canvasId: String,
    val baselineToken: String,
    val baselineNodeIds: Set<String>,
    val armedAtMs: Long,
    val fromPointQueue: Boolean,
    val highlightCreated: Boolean = false,
    var sawBusy: Boolean = false,
)

private data class PendingScheduleIntent(
    val workspaceId: String,
    val canvasId: String,
    val occurrenceId: String,
    val baselineToken: String,
    val targetStatus: ScheduleStatus,
    val armedAtMs: Long,
    var sawBusy: Boolean = false,
)

internal class CanvasMotionCoordinator {
    val activePopIns = mutableStateMapOf<String, NodePopVisual>()
    val activeCelebrations = mutableStateMapOf<String, ScheduleCelebrationVisual>()
    val extras = CanvasMotionExtrasHost()

    private val popJobs = LinkedHashMap<String, Job>()
    private val celebrationJobs = LinkedHashMap<String, Job>()
    private var activeWorkspaceId: String? = null
    private var activeCanvasId: String? = null
    private var lastStableToken: String? = null
    private var lastStableNodeIds: Set<String> = emptySet()
    private var lastObservedToken: String? = null
    private var pendingCreation: PendingCreationIntent? = null
    private var pendingSchedule: PendingScheduleIntent? = null
    private var pendingHistoryHaptic: Boolean = false
    private var pendingRecycleHaptic: Boolean = false

    fun armHistoryFeedback() {
        pendingHistoryHaptic = true
    }

    fun armStandaloneCreation(
        scene: Scene,
        fromPointQueue: Boolean = false,
        highlightCreated: Boolean = false,
    ) {
        val canvasId = scene.canvas ?: return
        val existing = pendingCreation
        val keepExisting =
            fromPointQueue &&
                existing != null &&
                existing.fromPointQueue &&
                existing.workspaceId == scene.workspace &&
                existing.canvasId == canvasId
        if (!keepExisting) {
            pendingCreation =
                PendingCreationIntent(
                    workspaceId = scene.workspace,
                    canvasId = canvasId,
                    baselineToken = scene.token,
                    baselineNodeIds = scene.nodes.mapTo(HashSet()) { it.id },
                    armedAtMs = SystemClock.elapsedRealtime(),
                    fromPointQueue = fromPointQueue,
                    highlightCreated = highlightCreated,
                )
        }
    }

    fun armScheduleCompletion(scene: Scene, occurrenceId: String, target: ScheduleStatus) {
        val canvasId = scene.canvas ?: return
        val isCompletion =
            target == ScheduleStatus.TODO_COMPLETE || target == ScheduleStatus.APPOINTMENT_COMPLETE
        if (isCompletion) {
            pendingSchedule =
                PendingScheduleIntent(
                    workspaceId = scene.workspace,
                    canvasId = canvasId,
                    occurrenceId = occurrenceId,
                    baselineToken = scene.token,
                    targetStatus = target,
                    armedAtMs = SystemClock.elapsedRealtime(),
                )
        }
    }

    fun disarmIntents() {
        pendingCreation = null
        pendingSchedule = null
        extras.disarmAll()
    }

    fun cancelPopIn(nodeId: String) {
        popJobs.remove(nodeId)?.cancel()
        activePopIns.remove(nodeId)
        extras.positionJobs.remove(nodeId)?.cancel()
        extras.activeNodeMotions.remove(nodeId)
    }

    fun clearAll(resetFeedback: Boolean = true) {
        popJobs.values.forEach { it.cancel() }
        popJobs.clear()
        celebrationJobs.values.forEach { it.cancel() }
        celebrationJobs.clear()
        activePopIns.clear()
        activeCelebrations.clear()
        extras.clearAll()
        pendingCreation = null
        pendingSchedule = null
        lastStableToken = null
        lastStableNodeIds = emptySet()
        if (resetFeedback) {
            pendingHistoryHaptic = false
            pendingRecycleHaptic = false
            lastObservedToken = null
        }
    }

    fun observeScreen(
        screen: WorkspaceScreen,
        scope: CoroutineScope,
        view: View,
        feedback: RulerFeedbackCoordinator,
        viewport: BoardViewport,
        points: Map<String, LayoutPoint>,
    ) {
        val scene = screen.scene
        if (scene == null) {
            activeWorkspaceId = null
            activeCanvasId = null
            clearAll(resetFeedback = true)
            return
        }
        syncSceneContext(scene)
        emitPendingHaptics(screen, scene, view, feedback)
        val liveIds = scene.nodes.mapTo(HashSet()) { it.id }
        popJobs.keys.filter { it !in liveIds }.forEach(::cancelPopIn)
        pruneInactiveCelebrations(liveIds, activeCelebrations, celebrationJobs)
        if (isSceneBlocked(screen)) {
            disarmIntents()
        } else {
            val canvasId = scene.canvas
            if (
                screen.creatingPoint?.let { it.parent == null } == true &&
                    pendingCreation == null &&
                    canvasId != null
            ) {
                pendingCreation =
                    createQueuedPointIntent(scene, canvasId, lastStableToken, lastStableNodeIds)
            }
            evaluateCreationIntent(screen, scene, scope)
            evaluateScheduleIntent(screen, scene, scope, view, feedback)
            extras.observeExtras(screen, scene, viewport, points, scope)
        }
        if (screen.creatingPoint == null) {
            lastStableToken = scene.token
            lastStableNodeIds = liveIds
        }
    }

    private fun syncSceneContext(scene: Scene) {
        if (scene.workspace != activeWorkspaceId || scene.canvas != activeCanvasId) {
            clearAll(resetFeedback = false)
            activeWorkspaceId = scene.workspace
            activeCanvasId = scene.canvas
        }
    }

    private fun emitPendingHaptics(
        screen: WorkspaceScreen,
        scene: Scene,
        view: View,
        feedback: RulerFeedbackCoordinator,
    ) {
        if (screen.recyclePending) pendingRecycleHaptic = true
        if (screen.error != null || screen.creationFailure != null) {
            pendingHistoryHaptic = false
            pendingRecycleHaptic = false
        }
        val sceneChanged = lastObservedToken != null && scene.token != lastObservedToken
        if (sceneChanged && !screen.recycleOverlay && screen.error == null) {
            if (pendingHistoryHaptic || pendingRecycleHaptic) {
                feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
                pendingHistoryHaptic = false
                pendingRecycleHaptic = false
            }
        }
        lastObservedToken = scene.token
    }

    private fun evaluateCreationIntent(
        screen: WorkspaceScreen,
        scene: Scene,
        scope: CoroutineScope,
    ) {
        val intent = pendingCreation ?: return
        val now = SystemClock.elapsedRealtime()
        val sameContext = scene.workspace == intent.workspaceId && scene.canvas == intent.canvasId
        if (now - intent.armedAtMs > INTENT_MAX_AGE_MS || !sameContext) {
            pendingCreation = null
        } else if (scene.token != intent.baselineToken) {
            pendingCreation =
                applyObservedCreation(
                    screen,
                    scene,
                    scope,
                    intent,
                    now,
                    activePopIns,
                    popJobs,
                    extras,
                )
        } else {
            intent.sawBusy = intent.sawBusy || screen.busy || screen.creatingPoint != null
            val idle =
                !screen.busy && screen.creatingPoint == null && screen.pendingPoints.isEmpty()
            if (intent.sawBusy && idle) pendingCreation = null
        }
    }

    private fun evaluateScheduleIntent(
        screen: WorkspaceScreen,
        scene: Scene,
        scope: CoroutineScope,
        view: View,
        feedback: RulerFeedbackCoordinator,
    ) {
        val intent = pendingSchedule ?: return
        val expired = SystemClock.elapsedRealtime() - intent.armedAtMs > INTENT_MAX_AGE_MS
        val sameContext = scene.workspace == intent.workspaceId && scene.canvas == intent.canvasId
        if (expired || !sameContext) {
            pendingSchedule = null
        } else if (scene.token != intent.baselineToken) {
            pendingSchedule = null
            val node = scene.nodes.find { it.id == intent.occurrenceId }
            if (node?.schedule == intent.targetStatus) {
                feedback.pulseFeedback(view, HapticStyle.DOUBLE_CONFIRM)
                launchSingleCelebration(
                    scope,
                    intent.occurrenceId,
                    intent.targetStatus,
                    activeCelebrations,
                    celebrationJobs,
                    E4_MAX_CONCURRENT,
                )
            }
        } else {
            if (screen.busy) intent.sawBusy = true
            if (intent.sawBusy && !screen.busy) pendingSchedule = null
        }
    }
}

internal fun createQueuedPointIntent(
    scene: Scene,
    canvasId: String,
    lastStableToken: String?,
    lastStableNodeIds: Set<String>,
): PendingCreationIntent =
    PendingCreationIntent(
        workspaceId = scene.workspace,
        canvasId = canvasId,
        baselineToken = lastStableToken ?: scene.token,
        baselineNodeIds = lastStableNodeIds,
        armedAtMs = SystemClock.elapsedRealtime(),
        fromPointQueue = true,
        sawBusy = true,
    )

internal fun pruneInactiveCelebrations(
    liveIds: Set<String>,
    activeCelebrations: MutableMap<String, ScheduleCelebrationVisual>,
    celebrationJobs: MutableMap<String, Job>,
) {
    celebrationJobs.keys
        .filter { it !in liveIds }
        .forEach { id ->
            celebrationJobs.remove(id)?.cancel()
            activeCelebrations.remove(id)
        }
}

internal fun applyObservedCreation(
    screen: WorkspaceScreen,
    scene: Scene,
    scope: CoroutineScope,
    intent: PendingCreationIntent,
    now: Long,
    activePopIns: MutableMap<String, NodePopVisual>,
    popJobs: MutableMap<String, Job>,
    extras: CanvasMotionExtrasHost,
): PendingCreationIntent? {
    val added = ArrayList<String>()
    scene.nodes.forEach { node ->
        if (node.parent == null && node.id !in intent.baselineNodeIds) added.add(node.id)
    }
    if (added.isNotEmpty()) {
        if (added.size <= E1_MAX_BATCH_NODES) {
            launchPopInBatch(scope, added, activePopIns, popJobs, E1_MAX_CONCURRENT)
            if (intent.highlightCreated && added.size == 1) {
                extras.armJumpHighlight(added.first())
            }
        }
        val queueActive = screen.creatingPoint != null || screen.pendingPoints.isNotEmpty()
        return if (intent.fromPointQueue && queueActive) {
            intent.copy(
                baselineToken = scene.token,
                baselineNodeIds = scene.nodes.mapTo(HashSet()) { it.id },
                armedAtMs = now,
                sawBusy = true,
            )
        } else {
            null
        }
    }
    intent.sawBusy = intent.sawBusy || screen.busy || screen.creatingPoint != null
    return intent
}

internal val LocalCanvasMotion =
    staticCompositionLocalOf<CanvasMotionCoordinator> { error("CanvasMotion missing") }

@Composable
internal fun CanvasMotionEffect(
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    points: Map<String, LayoutPoint>,
    heldNodeId: String? = null,
) {
    val motion = LocalCanvasMotion.current
    val view = LocalView.current
    val feedback = LocalRulerFeedback.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(heldNodeId) { if (heldNodeId != null) motion.cancelPopIn(heldNodeId) }
    LaunchedEffect(
        screen.scene?.token,
        screen.scene?.temporaryFocus,
        screen.layoutStatus,
        screen.busy,
        screen.recyclePending,
        screen.creatingPoint,
        screen.pendingPoints.size,
        screen.error,
        screen.creationFailure,
        screen.review,
        screen.recycleOverlay,
    ) {
        motion.observeScreen(screen, scope, view, feedback, viewport, points)
    }
    CanvasInteractionHapticEffect(screen, view, feedback)
}

@Composable
private fun CanvasInteractionHapticEffect(
    screen: WorkspaceScreen,
    view: View,
    feedback: RulerFeedbackCoordinator,
) {
    val boxSize = screen.interaction.boxSelection?.size
    var lastBoxSize by remember { mutableIntStateOf(0) }
    LaunchedEffect(boxSize) {
        if (boxSize != null && boxSize != lastBoxSize) {
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
        }
        lastBoxSize = boxSize ?: 0
    }
    val linkStart = screen.interaction.linkStart
    val freeStart = screen.interaction.lines.freeStart
    LaunchedEffect(linkStart, freeStart) {
        if (linkStart != null || freeStart != null) {
            feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
        }
    }
    val linkFeedback = screen.interaction.feedback
    val notice = screen.notice
    LaunchedEffect(linkFeedback, notice) {
        if (linkFeedback == "连线已保存" || notice == "连线已保存") {
            feedback.pulseFeedback(view, HapticStyle.DOUBLE_CONFIRM)
        }
    }
}
