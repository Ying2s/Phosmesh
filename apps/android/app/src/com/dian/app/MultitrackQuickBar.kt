package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dian.model.TimelineAxisItem
import com.dian.model.TimelineCanvasProjection
import com.dian.model.TimelineRulerModel
import com.dian.model.TimelineScheduleTarget
import com.dian.model.TimelineTrackAxis
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.focusTimelineOccurrence
import kotlinx.coroutines.CoroutineScope

private const val QUICK_BAR_ALPHA = 0.94f
private val QUICK_BUTTON_HEIGHT = 40.dp
private val QUICK_ICON_SIZE = 14.dp
private val QUICK_BUTTON_PADDING = PaddingValues(horizontal = 10.dp, vertical = 6.dp)

@Composable
internal fun rememberMultitrackRadarItems(
    screen: WorkspaceScreen,
    projection: TimelineCanvasProjection?,
    viewport: BoardViewport,
    chromeBounds: CanvasChromeBounds,
    controller: WorkspaceController,
): List<RadialMenuItem> {
    val scene = screen.scene
    if (scene == null || projection == null) return emptyList()
    val slots =
        remember(scene.token, scene.nodes, scene.hiddenNodes) {
            TimelineRulerModel.buildSlots(scene)
        }
    val targets =
        remember(scene.token, slots, scene.nodes, scene.hiddenNodes) {
            TimelineRulerModel.incompleteTargets(scene, slots)
        }
    var lastCycledOcc by remember(scene.canvas) { mutableStateOf<String?>(null) }
    val activeOcc = screen.timelineFocus?.activeOccurrenceId ?: screen.selectedNode ?: lastCycledOcc
    val nextTarget =
        if (targets.isNotEmpty()) TimelineRulerModel.nextIncompleteTarget(targets, activeOcc)
        else null
    val scope = rememberCoroutineScope()
    val motion = LocalCanvasMotion.current
    return buildList {
        if (scene.tracks.isNotEmpty()) {
            add(
                RadialMenuItem(
                    label = "回今天",
                    icon = AppIcons.Calendar,
                    enabled = !screen.busy,
                    contentDescription = "回到今天",
                ) {
                    focusTodayAnchor(screen, projection, viewport, chromeBounds, scope, motion)
                }
            )
        }
        if (targets.isNotEmpty() && nextTarget != null) {
            val visual = scheduleVisual(nextTarget.schedule)
            add(
                RadialMenuItem(
                    label = "未完成 ${targets.size}",
                    icon = visual.icon,
                    enabled = !screen.busy,
                    contentDescription = "跳到下一个未完成项",
                ) {
                    lastCycledOcc = nextTarget.occurrenceId
                    triggerRulerJump(scope, motion, nextTarget.occurrenceId) {
                        controller.focusTimelineOccurrence(nextTarget.occurrenceId, explicit = true)
                    }
                }
            )
        }
    }
}

/**
 * Floating quick-jump controls replacing the global sliding ruler on schema-3 multitrack timelines:
 * focuses the resolved track's built-in "今日" marker and cycles cross-track incomplete schedule
 * items.
 */
@Composable
internal fun MultitrackQuickBar(
    screen: WorkspaceScreen,
    projection: TimelineCanvasProjection,
    viewport: BoardViewport,
    chromeBounds: CanvasChromeBounds,
    controller: WorkspaceController,
    modifier: Modifier = Modifier,
) {
    val scene = screen.scene ?: return
    val slots =
        remember(scene.token, scene.nodes, scene.hiddenNodes) {
            TimelineRulerModel.buildSlots(scene)
        }
    val targets =
        remember(scene.token, slots, scene.nodes, scene.hiddenNodes) {
            TimelineRulerModel.incompleteTargets(scene, slots)
        }
    var lastCycledOcc by remember(scene.canvas) { mutableStateOf<String?>(null) }
    val activeOcc = screen.timelineFocus?.activeOccurrenceId ?: screen.selectedNode ?: lastCycledOcc
    val nextTarget =
        if (targets.isNotEmpty()) TimelineRulerModel.nextIncompleteTarget(targets, activeOcc)
        else null
    val scope = rememberCoroutineScope()
    val motion = LocalCanvasMotion.current

    Surface(
        modifier = modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = QUICK_BAR_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (scene.tracks.isNotEmpty()) {
                ReturnTodayButton(enabled = !screen.busy) {
                    focusTodayAnchor(screen, projection, viewport, chromeBounds, scope, motion)
                }
            }
            if (targets.isNotEmpty() && nextTarget != null) {
                IncompleteJumpButton(
                    totalCount = targets.size,
                    nextTarget = nextTarget,
                    enabled = !screen.busy,
                ) {
                    lastCycledOcc = nextTarget.occurrenceId
                    triggerRulerJump(scope, motion, nextTarget.occurrenceId) {
                        controller.focusTimelineOccurrence(nextTarget.occurrenceId, explicit = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReturnTodayButton(enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        contentPadding = QUICK_BUTTON_PADDING,
        modifier =
            Modifier.heightIn(min = QUICK_BUTTON_HEIGHT).semantics { contentDescription = "回到今天" },
    ) {
        Icon(
            AppIcons.Calendar,
            contentDescription = null,
            modifier = Modifier.size(QUICK_ICON_SIZE),
        )
        Spacer(Modifier.width(4.dp))
        Text("回今天", style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

@Composable
private fun IncompleteJumpButton(
    totalCount: Int,
    nextTarget: TimelineScheduleTarget,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val visual = scheduleVisual(nextTarget.schedule)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        contentPadding = QUICK_BUTTON_PADDING,
        modifier =
            Modifier.heightIn(min = QUICK_BUTTON_HEIGHT).semantics {
                contentDescription = "跳到下一个未完成项"
            },
    ) {
        Icon(visual.icon, contentDescription = null, modifier = Modifier.size(QUICK_ICON_SIZE))
        Spacer(Modifier.width(4.dp))
        Text("未完成 $totalCount", style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

private fun focusTodayAnchor(
    screen: WorkspaceScreen,
    projection: TimelineCanvasProjection,
    viewport: BoardViewport,
    chromeBounds: CanvasChromeBounds,
    scope: CoroutineScope,
    motion: CanvasMotionCoordinator,
) {
    val scene = screen.scene ?: return
    val target =
        TimelineTrackAxis.resolveTodayFocusPoint(
            projection = projection,
            selectedNodeId = screen.selectedNode,
            activeStyleTrackId = screen.interaction.style.track,
            tracks = scene.tracks,
            nodes = scene.nodes,
        ) ?: return
    val center = computeUnobstructedRect(chromeBounds)?.center
    viewport.animateFocusTo(target, scope, center)

    val selectedOccToday =
        screen.selectedNode
            ?.let { id -> scene.nodes.find { it.id == id } }
            ?.takeIf { it.event?.day == projection.today.toString() }
            ?.id
    val trackOccToday =
        selectedOccToday
            ?: projection.tracks.values
                .firstOrNull { it.todayCenter == target }
                ?.items
                ?.filterIsInstance<TimelineAxisItem.DateGroup>()
                ?.firstOrNull { it.isToday }
                ?.occurrenceIds
                ?.firstOrNull()
    trackOccToday?.let { occId -> launchJumpPulseAnimation(scope, occId, motion.extras) }
}
