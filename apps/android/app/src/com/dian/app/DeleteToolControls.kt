package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.previewSelectedRemoval
import com.dian.model.selectionPins
import com.dian.model.setSelectedPinned
import com.dian.model.useBoxSelection

private const val MULTI_BAR_ALPHA = 0.96f

@Composable
internal fun DeleteToolControls(screen: WorkspaceScreen, controller: WorkspaceController) {
    if (screen.interaction.placement != null) return GroupPlacementBar(screen, controller)
    val selection = screen.interaction.boxSelection
    val enabled = !screen.busy && !screen.reconciliationBlocked && !screen.recycleOverlay
    val isContextualMulti = screen.activeTool == null && selection != null
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color =
            if (isContextualMulti) colors.surfaceContainerLowest.copy(alpha = MULTI_BAR_ALPHA)
            else colors.secondaryContainer,
        contentColor = if (isContextualMulti) colors.onSurface else colors.onSecondaryContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = if (isContextualMulti) 4.dp else 2.dp,
    ) {
        Row(
            Modifier.horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selection == null) {
                TextButton(onClick = { controller.useBoxSelection(true) }, enabled = enabled) {
                    Text("框选")
                }
                Text("点击节点或连线移除", style = MaterialTheme.typography.labelMedium)
            } else {
                SelectedBoxActionsRow(selection, screen, controller, enabled)
            }
        }
    }
}

@Composable
private fun SelectedBoxActionsRow(
    selection: Set<String>,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    enabled: Boolean,
) {
    val motion = LocalCanvasMotion.current
    val internalRelCount =
        remember(screen.scene?.relations, selection) {
            if (selection.size < 2) 0
            else {
                screen.scene?.relations.orEmpty().count {
                    it.edge.from in selection && it.edge.to in selection
                }
            }
        }
    ToolbarIconAction(
        icon = AppIcons.Close,
        label = if (screen.activeTool == null) "取消" else "点删",
        enabled = enabled,
    ) {
        controller.useBoxSelection(false)
    }
    Text(
        "已选 ${selection.size} 个点",
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    if (internalRelCount > 0) {
        Text(
            "· $internalRelCount 线",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 4.dp),
        )
    }
    MoveSelectionButton(screen, controller, enabled)
    ToolbarIconAction(
        icon = AppIcons.Trash,
        label = "删除所选",
        enabled = enabled && !screen.dirty && selection.isNotEmpty(),
        tint = MaterialTheme.colorScheme.error,
    ) {
        screen.scene?.let { motion.extras.armRecycleDeletion(it) }
        controller.previewSelectedRemoval()
    }
    if (screen.activeTool == null) SelectionMore(screen, controller, enabled)
}

@Composable
private fun SelectionMore(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    enabled: Boolean,
) {
    val plan =
        remember(screen.scene, screen.interaction, screen.dirty, enabled, screen.viewing) {
            screen.selectionPins()
        } ?: return
    var expanded by remember(plan) { mutableStateOf(false) }
    Box {
        ToolbarIconAction(AppIcons.More, "更多", enabled = enabled) { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (plan.pinCount > 0)
                DropdownMenuItem(
                    text = { Text("固定 ${plan.pinCount} 个点") },
                    onClick = {
                        expanded = false
                        controller.setSelectedPinned(plan, true)
                    },
                )
            if (plan.releaseCount > 0)
                DropdownMenuItem(
                    text = { Text("取消固定 ${plan.releaseCount} 个点") },
                    onClick = {
                        expanded = false
                        controller.setSelectedPinned(plan, false)
                    },
                )
        }
    }
}
