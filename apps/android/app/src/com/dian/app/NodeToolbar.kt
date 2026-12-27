package com.dian.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasTool
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.activateTool
import com.dian.model.edit
import com.dian.model.selectNode

internal fun WorkspaceScreen.toolbarNode(narrative: Narrative): NodeInfo? {
    val browsing = narrative == Narrative.MINDMAP && activeTool == null && !viewing
    val pending =
        interaction.branch != null || interaction.edge != null || interaction.boxSelection != null
    val selected = selectedNode ?: return null
    return if (browsing && !pending && editor == null) scene?.nodes?.find { it.id == selected }
    else null
}

@Composable
internal fun NodeToolbarActions(
    node: NodeInfo,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val scene = screen.scene ?: return
    val ready = !screen.busy && !screen.reconciliationBlocked && !screen.recycleOverlay
    val enabled = ready && !screen.dirty && screen.review == null
    val legacy = scene.graphSchema == 1
    val adjustable = if (legacy) scene.unsupportedCoordinates.isEmpty() else node.geometry != null
    var upgrade by remember(node.id, scene.token) { mutableStateOf(false) }
    ToolbarIconAction(AppIcons.Back, "返回", enabled = !screen.busy) {
        controller.selectNode(null)
    }
    ToolbarIconAction(AppIcons.Edit, "编辑", enabled = ready) {
        controller.edit(node.module, node.id)
    }
    ToolbarIconAction(CanvasIcons.ChildNode, "子节点", enabled = enabled) {
        dialog(DialogRequest.Module(node.id))
    }
    ToolbarIconAction(CanvasIcons.Resize, "调整", enabled = enabled && adjustable) {
        if (legacy) upgrade = true else controller.activateTool(CanvasTool.RESIZE)
    }
    NodeMoreActions(node, scene.token, enabled, dialog)
    VerticalDivider(Modifier.height(24.dp))
    if (upgrade) GeometryUpgrade(scene, controller) { upgrade = false }
}

@Composable
private fun NodeMoreActions(
    node: NodeInfo,
    token: String,
    enabled: Boolean,
    dialog: (DialogRequest) -> Unit,
) {
    var expanded by remember(node.id, enabled) { mutableStateOf(false) }
    Box {
        ToolbarIconAction(AppIcons.More, "更多", enabled = enabled) { expanded = true }
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("引用为子节点") },
                onClick = {
                    expanded = false
                    dialog(DialogRequest.Module(node.id, true))
                },
            )
            DropdownMenuItem(
                text = { Text("关系图谱") },
                onClick = {
                    expanded = false
                    dialog(DialogRequest.Relations(token, node.id))
                },
            )
            DropdownMenuItem(
                text = { Text("建立普通关联") },
                onClick = {
                    expanded = false
                    dialog(DialogRequest.Target(node.id))
                },
            )
            DropdownMenuItem(
                text = { Text("调整父节点") },
                onClick = {
                    expanded = false
                    dialog(DialogRequest.Target(node.id, true))
                },
            )
        }
    }
}
