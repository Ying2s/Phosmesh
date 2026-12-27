package com.dian.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.dian.model.CanvasTool
import com.dian.model.NodeInfo
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.setOccurrenceSchedule

internal class ScheduleConfirmation(
    val workspaceId: String,
    val canvasId: String,
    val occurrenceId: String,
    val title: String,
    val expectedSchedule: ScheduleStatus,
    val targetSchedule: ScheduleStatus,
)

internal fun canMutateSchedule(screen: WorkspaceScreen, requireBrowsingTool: Boolean): Boolean =
    !screen.busy &&
        !screen.dirty &&
        !screen.reconciliationBlocked &&
        screen.review == null &&
        !screen.recycleOverlay &&
        screen.editor == null &&
        (!requireBrowsingTool ||
            screen.activeTool == null ||
            screen.activeTool == CanvasTool.BROWSE)

internal fun appointmentToggleTarget(current: ScheduleStatus?): ScheduleStatus? =
    when (current) {
        ScheduleStatus.APPOINTMENT_INCOMPLETE -> ScheduleStatus.APPOINTMENT_COMPLETE
        ScheduleStatus.APPOINTMENT_COMPLETE -> ScheduleStatus.APPOINTMENT_INCOMPLETE
        else -> null
    }

internal fun nextQuickScheduleTarget(
    current: ScheduleStatus,
    clicked: ScheduleStatus,
): ScheduleStatus? =
    when {
        current != clicked -> clicked
        clicked == ScheduleStatus.TODO_INCOMPLETE -> ScheduleStatus.TODO_COMPLETE
        else -> null
    }

internal fun scheduleBadgeAction(
    node: NodeInfo,
    title: String,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    onRequestAppointmentToggle: (NodeInfo, String) -> Unit,
    onScheduleMutation: (String, ScheduleStatus) -> Unit = { _, _ -> },
): (() -> Unit)? {
    if (!canMutateSchedule(screen, requireBrowsingTool = true)) return null
    return when (node.schedule) {
        ScheduleStatus.TODO_INCOMPLETE -> {
            {
                onScheduleMutation(node.id, ScheduleStatus.TODO_COMPLETE)
                controller.setOccurrenceSchedule(node.id, ScheduleStatus.TODO_COMPLETE)
            }
        }
        ScheduleStatus.APPOINTMENT_INCOMPLETE,
        ScheduleStatus.APPOINTMENT_COMPLETE -> {
            { onRequestAppointmentToggle(node, title) }
        }
        else -> null
    }
}

@Composable
internal fun AppointmentToggleDialog(
    pending: ScheduleConfirmation?,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    onDismiss: () -> Unit,
) {
    val active = pending ?: return
    val scene = screen.scene
    val motion = LocalCanvasMotion.current
    val liveNode =
        scene
            ?.takeIf { it.workspace == active.workspaceId && it.canvas == active.canvasId }
            ?.nodes
            ?.find { it.id == active.occurrenceId }
    val validTarget = liveNode != null && liveNode.schedule == active.expectedSchedule
    LaunchedEffect(active, scene?.token, validTarget) {
        if (!validTarget) onDismiss()
    }
    if (!validTarget) return
    var submitted by remember(active) { mutableStateOf(false) }
    val canConfirm = !submitted && canMutateSchedule(screen, requireBrowsingTool = false)
    val completing = active.targetSchedule == ScheduleStatus.APPOINTMENT_COMPLETE
    val dialogTitle = if (completing) "真的完成了吗 :P" else "将约定改回未完成？"
    val dialogBody =
        if (completing) "将「${active.title}」标记为约定已完成。" else "将「${active.title}」恢复为约定未完成状态。"
    val confirmLabel = if (completing) "标记已完成" else "改回未完成"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = { Text(dialogBody) },
        confirmButton = {
            TextButton(
                onClick = {
                    if (canConfirm) {
                        submitted = true
                        if (completing) {
                            motion.armScheduleCompletion(
                                scene,
                                active.occurrenceId,
                                active.targetSchedule,
                            )
                        }
                        onDismiss()
                        controller.setOccurrenceSchedule(active.occurrenceId, active.targetSchedule)
                    }
                },
                enabled = canConfirm,
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
