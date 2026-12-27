package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.SelectedAssociation
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.cancelCanvasAction
import com.dian.model.deleteCanvasLine
import com.dian.model.disconnect
import com.dian.model.editAssociationCurve
import com.dian.model.previewRelationRemoval
import com.dian.model.reconnectAssociation
import com.dian.model.resetAssociationAnchors
import com.dian.model.reverseAssociation
import com.dian.model.sharedRelation
import com.dian.model.straightenAssociation
import com.dian.model.supportsSharedRelations

@Composable
internal fun AssociationToolbar(
    selection: SelectedAssociation,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
) {
    val enabled = !screen.busy && !screen.dirty && !screen.reconciliationBlocked
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ToolbarIconAction(AppIcons.Back, "收起", enabled = !screen.busy) {
                controller.cancelCanvasAction()
            }
            RelationNameButton(selection, screen, controller, enabled)
            ToolbarIconAction(CanvasIcons.CurveLine, "编辑曲线", enabled = enabled) {
                controller.editAssociationCurve(selection)
            }
            ToolbarIconAction(CanvasIcons.ReverseArrow, "反转方向", enabled = enabled) {
                controller.reverseAssociation(selection)
            }
            ToolbarIconAction(
                AppIcons.Trash,
                "删除连线",
                enabled = enabled,
                tint = MaterialTheme.colorScheme.error,
            ) {
                controller.deleteCanvasLine(selection.hit)
            }
            AssociationMenu(selection, screen, controller, enabled)
        }
    }
}

@Composable
private fun AssociationMenu(
    selection: SelectedAssociation,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    enabled: Boolean,
) {
    val hit = selection.hit
    var more by remember(hit, enabled) { mutableStateOf(false) }
    var changeStart by
        remember(hit, enabled, screen.scene?.token, screen.interaction.epoch) {
            mutableStateOf<Boolean?>(null)
        }
    changeStart?.let { start ->
        EndpointDialog(screen, selection, start, { changeStart = null }) { node ->
            changeStart = null
            controller.reconnectAssociation(selection, start, node)
        }
    }
    Box {
        ToolbarIconAction(AppIcons.More, "更多", enabled = enabled) { more = true }
        DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
            DropdownMenuItem(
                text = { Text(hitLabel(hit, screen)) },
                enabled = false,
                onClick = {},
            )
            DropdownMenuItem(
                text = { Text("更换起点") },
                onClick = {
                    more = false
                    changeStart = true
                },
            )
            DropdownMenuItem(
                text = { Text("更换终点") },
                onClick = {
                    more = false
                    changeStart = false
                },
            )
            ReconnectToggle { more = false }
            ResetLineItems(selection, controller) { more = false }
            DropdownMenuItem(
                text = {
                    Text(if (screen.scene?.supportsSharedRelations == true) "从本画布移除" else "断开连线")
                },
                onClick = {
                    more = false
                    controller.disconnect(hit)
                },
            )
            val scene = screen.scene
            val shared = scene?.takeIf { it.supportsSharedRelations }?.sharedRelation(hit.relation)
            if (scene != null && shared != null) {
                DropdownMenuItem(
                    text = { Text("删除关系", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        more = false
                        controller.previewRelationRemoval(scene.token, shared.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun EndpointDialog(
    screen: WorkspaceScreen,
    selection: SelectedAssociation,
    start: Boolean,
    dismiss: () -> Unit,
    confirm: (String) -> Unit,
) {
    val scene = screen.scene ?: return
    val hit = selection.hit
    val targets =
        remember(scene, hit) { scene.nodes.filter { it.id != hit.from && it.id != hit.to } }
    var chosen by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (start) "更换起点" else "更换终点") },
        text = {
            LazyColumn {
                item { Text(hitLabel(hit, screen)) }
                if (targets.isEmpty()) item { Text("当前画布没有其他可见节点") }
                items(targets, key = { it.id }) { node ->
                    val selected = chosen == node.id
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(selected, role = Role.RadioButton) {
                                chosen = node.id
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(
                                scene.modules[node.module]?.title?.ifBlank { "未命名点" } ?: node.module
                            )
                            Text(node.id, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = chosen != null, onClick = { chosen?.let(confirm) }) {
                Text("确认换接")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
private fun ReconnectToggle(dismiss: () -> Unit) {
    val feedback = LocalRulerFeedback.current
    val settings by feedback.settings.collectAsStateWithLifecycle()
    DropdownMenuItem(
        text = { Text(if (settings.reconnectEnabled) "关闭拖动换接" else "开启拖动换接") },
        onClick = {
            dismiss()
            feedback.reconnectEnabled = !settings.reconnectEnabled
        },
    )
}

@Composable
private fun ResetLineItems(
    selection: SelectedAssociation,
    controller: WorkspaceController,
    dismiss: () -> Unit,
) {
    if (selection.anchored)
        DropdownMenuItem(
            text = { Text("恢复自动锚点") },
            onClick = {
                dismiss()
                controller.resetAssociationAnchors(selection)
            },
        )
    if (selection.curved)
        DropdownMenuItem(
            text = { Text("恢复直线") },
            onClick = {
                dismiss()
                controller.straightenAssociation(selection)
            },
        )
}
