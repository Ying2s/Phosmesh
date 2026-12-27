package com.dian.app

import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import com.dian.model.RulerDragTracker
import com.dian.model.TimelineRulerSlot
import com.dian.model.WorkspaceController
import com.dian.model.focusTimelineOccurrence
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val MAX_FLING_SLOTS_PER_SEC = 12.0
private const val MIN_FLING_SLOTS_PER_SEC = 1.2
private const val MAX_FLING_SLOTS = 6.0
private const val FLING_TRAVEL_FACTOR = 0.5
private const val MIN_FLING_DURATION_MS = 120
private const val MAX_FLING_DURATION_MS = 350
private const val MIN_FLING_DISTANCE = 0.05
private const val SNAP_EPSILON = 0.001f

internal data class RulerFlingPlan(val targetSlot: Int, val durationMs: Int, val isFling: Boolean)

internal class RulerMotionRunner(
    val tracker: RulerDragTracker,
    val snapAnim: Animatable<Float, AnimationVector1D>,
    val scope: CoroutineScope,
)

internal class RulerMotionCallbacks(
    val onFramePos: (Float) -> Unit,
    val onSlotCrossed: (Int) -> Unit,
    val onSettled: (Int) -> Unit,
)

internal class RulerSyncState(val canvasId: String?) {
    var displayPos by mutableFloatStateOf(0f)
    var dragging by mutableStateOf(false)
    var snapJob: Job? = null
    var lastRequestedFocusSlot: Int? = null

    fun onSlotsChanged(tracker: RulerDragTracker, slotCount: Int, focusIndex: Int) {
        snapJob?.cancel()
        snapJob = null
        lastRequestedFocusSlot = null
        syncTrackerIfIdle(tracker, slotCount, focusIndex)
    }

    fun onFocusIndexChanged(tracker: RulerDragTracker, slotCount: Int, focusIndex: Int) {
        if (focusIndex == lastRequestedFocusSlot) {
            lastRequestedFocusSlot = null
        } else {
            snapJob?.cancel()
            snapJob = null
            syncTrackerIfIdle(tracker, slotCount, focusIndex)
        }
    }

    private fun syncTrackerIfIdle(tracker: RulerDragTracker, slotCount: Int, focusIndex: Int) {
        val outOfSync = tracker.slotCount != slotCount || focusIndex != tracker.activeIndex
        if (!dragging && outOfSync) {
            tracker.sync(slotCount, focusIndex)
            displayPos = tracker.displayPosition.toFloat()
        }
    }
}

internal class RulerInteractionHost(
    val slots: List<TimelineRulerSlot>,
    val priorities: List<RulerSlotPriority>,
    val runner: RulerMotionRunner,
    val viewport: BoardViewport,
    val controller: WorkspaceController,
    val feedback: RulerFeedbackCoordinator,
    val view: View,
    val pitchPx: Float,
    val syncState: RulerSyncState,
) {
    fun cancelMotion() {
        val wasMoving = syncState.snapJob?.isActive == true
        syncState.snapJob?.cancel()
        syncState.snapJob = null
        if (wasMoving && slots.isNotEmpty()) {
            val settled = runner.tracker.nearestIndex()
            runner.tracker.snapTo(settled)
            syncState.displayPos = runner.tracker.displayPosition.toFloat()
            syncState.lastRequestedFocusSlot = settled
            controller.focusTimelineOccurrence(slots[settled].occurrenceId, explicit = true)
        }
    }

    fun jumpToIndex(targetSlot: Int, occOverride: String?) {
        if (slots.isEmpty()) return
        syncState.snapJob?.cancel()
        viewport.cancelSmoothFocus()
        val clamped = targetSlot.coerceIn(0, slots.lastIndex)
        val step = runner.tracker.snapTo(clamped)
        step.crossedSlots.lastOrNull()?.let(::emitCrossFeedback)
        syncState.lastRequestedFocusSlot = clamped
        controller.focusTimelineOccurrence(
            occOverride ?: slots[clamped].occurrenceId,
            explicit = true,
        )
        syncState.snapJob =
            launchRulerSnap(runner, syncState.displayPos, clamped) { syncState.displayPos = it }
    }

    fun dragDelta(deltaPx: Float) {
        if (slots.isEmpty() || pitchPx <= SNAP_EPSILON) return
        syncState.dragging = true
        syncState.snapJob?.cancel()
        syncState.snapJob = null
        viewport.cancelSmoothFocus()
        val step = runner.tracker.dragBy((-deltaPx / pitchPx).toDouble())
        syncState.displayPos = step.displayPosition.toFloat()
        step.crossedSlots.lastOrNull()?.let { crossed ->
            emitCrossFeedback(crossed)
            syncState.lastRequestedFocusSlot = crossed
            controller.focusTimelineOccurrence(slots[crossed].occurrenceId, explicit = true)
        }
    }

    fun dragEnd(velocityPxPerSec: Float) {
        syncState.dragging = false
        if (slots.isEmpty()) return
        val plan = planRulerFling(runner.tracker.rawPosition, velocityPxPerSec, pitchPx, slots.size)
        if (plan.isFling) {
            syncState.snapJob =
                launchRulerFling(
                    runner = runner,
                    startRaw = runner.tracker.rawPosition.toFloat(),
                    plan = plan,
                    callbacks =
                        RulerMotionCallbacks(
                            onFramePos = { syncState.displayPos = it },
                            onSlotCrossed = ::emitCrossFeedback,
                            onSettled = { landed ->
                                syncState.snapJob = null
                                syncState.lastRequestedFocusSlot = landed
                                controller.focusTimelineOccurrence(
                                    slots[landed].occurrenceId,
                                    explicit = true,
                                )
                            },
                        ),
                )
        } else {
            val target = runner.tracker.nearestIndex()
            val step = runner.tracker.snapTo(target)
            if (step.crossedSlots.isNotEmpty()) {
                emitCrossFeedback(step.crossedSlots.last())
                syncState.lastRequestedFocusSlot = target
                controller.focusTimelineOccurrence(slots[target].occurrenceId, explicit = true)
            }
            syncState.snapJob =
                launchRulerSnap(runner, syncState.displayPos, target) { syncState.displayPos = it }
        }
    }

    private fun emitCrossFeedback(slotIndex: Int) {
        val priority = priorities.getOrElse(slotIndex) { RulerSlotPriority.NORMAL }
        feedback.onSlotCrossed(view, priority, userInitiated = true)
    }
}

internal fun planRulerFling(
    currentRaw: Double,
    velocityPxPerSec: Float,
    pitchPx: Float,
    slotCount: Int,
): RulerFlingPlan {
    val validInputs = slotCount > 1 && velocityPxPerSec.isFinite() && pitchPx > SNAP_EPSILON
    val clamped = if (slotCount > 1) currentRaw.roundToInt().coerceIn(0, slotCount - 1) else 0
    val slotVelocity =
        if (validInputs) {
            (-velocityPxPerSec / pitchPx)
                .toDouble()
                .coerceIn(-MAX_FLING_SLOTS_PER_SEC, MAX_FLING_SLOTS_PER_SEC)
        } else {
            0.0
        }
    val travel = (slotVelocity * FLING_TRAVEL_FACTOR).coerceIn(-MAX_FLING_SLOTS, MAX_FLING_SLOTS)
    val target =
        if (validInputs) (currentRaw + travel).roundToInt().coerceIn(0, slotCount - 1) else clamped
    val distance = abs(target - currentRaw)
    val shouldFling =
        validInputs &&
            abs(slotVelocity) >= MIN_FLING_SLOTS_PER_SEC &&
            distance >= MIN_FLING_DISTANCE
    return if (!shouldFling) {
        RulerFlingPlan(clamped, 0, isFling = false)
    } else {
        val ratio = (distance / MAX_FLING_SLOTS).coerceIn(0.0, 1.0)
        val duration =
            (MIN_FLING_DURATION_MS + ratio * (MAX_FLING_DURATION_MS - MIN_FLING_DURATION_MS))
                .roundToInt()
                .coerceIn(MIN_FLING_DURATION_MS, MAX_FLING_DURATION_MS)
        RulerFlingPlan(target, duration, isFling = true)
    }
}

internal fun Modifier.cancelMotionOnTouch(key: Int, onTouchDown: () -> Unit): Modifier =
    pointerInput(key) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.any { it.changedToDownIgnoreConsumed() }) {
                    onTouchDown()
                }
            }
        }
    }

internal fun launchRulerFling(
    runner: RulerMotionRunner,
    startRaw: Float,
    plan: RulerFlingPlan,
    callbacks: RulerMotionCallbacks,
): Job =
    runner.scope.launch {
        runner.snapAnim.snapTo(startRaw)
        runner.snapAnim.animateTo(
            plan.targetSlot.toFloat(),
            animationSpec = tween(durationMillis = plan.durationMs, easing = FastOutSlowInEasing),
        ) {
            val step = runner.tracker.setRawPosition(value.toDouble())
            callbacks.onFramePos(step.displayPosition.toFloat())
            step.crossedSlots.lastOrNull()?.let(callbacks.onSlotCrossed)
        }
        val finalStep = runner.tracker.snapTo(plan.targetSlot)
        callbacks.onFramePos(finalStep.displayPosition.toFloat())
        if (finalStep.crossedSlots.isNotEmpty()) {
            callbacks.onSlotCrossed(plan.targetSlot)
        }
        callbacks.onSettled(plan.targetSlot)
    }

internal fun launchRulerSnap(
    runner: RulerMotionRunner,
    startDisplayPos: Float,
    targetSlot: Int,
    onUpdate: (Float) -> Unit,
): Job =
    runner.scope.launch {
        runner.snapAnim.snapTo(startDisplayPos)
        runner.snapAnim.animateTo(
            targetSlot.toFloat(),
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        ) {
            onUpdate(value)
        }
    }
