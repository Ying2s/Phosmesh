package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.GraphAction
import com.dian.model.LayoutNode
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.Scene
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.graph
import com.dian.model.navigate
import com.dian.model.previewRemoval
import com.dian.model.setOccurrenceSchedule
import com.dian.model.toggleBranch

private const val RECYCLE_CARD_ALPHA = 0.55f
private const val RECYCLE_BORDER_ALPHA = 0.35f

@Composable
internal fun InspectorPaneContent(
    screen: WorkspaceScreen,
    node: NodeInfo?,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    SectionCard("链接与引用") { DocumentLinksPanel(screen, controller, dialog) }
    SectionCard("标签与段落") { DocumentTagPanel(screen, controller, dialog) }
    if (node != null && !screen.viewing) {
        SectionCard("此处的结构与显示") { OccurrencePanel(node, screen, controller, dialog) }
    }
    if (!screen.viewing) RecycleButtons(screen, controller)
}

@Composable
private fun RecycleButtons(screen: WorkspaceScreen, controller: WorkspaceController) {
    val module = screen.draft?.module ?: return
    val enabled = !screen.busy && !screen.dirty && !screen.recyclePending
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = RECYCLE_CARD_ALPHA),
        border =
            BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.error.copy(alpha = RECYCLE_BORDER_ALPHA),
            ),
    ) {
        Column(
            Modifier.padding(AppSpace.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Text(
                "移入回收站",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                "确认前会列出受影响的位置、子画布和共享内容。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                screen.occurrence?.let { occurrence ->
                    OutlinedButton(
                        onClick = { controller.previewRemoval(occurrence, false) },
                        enabled = enabled,
                    ) {
                        Text("移除此处及分支…")
                    }
                }
                OutlinedButton(
                    onClick = { controller.previewRemoval(module, true) },
                    enabled = enabled,
                ) {
                    Text("全局移除模块…")
                }
            }
        }
    }
}

@Composable
private fun OccurrencePanel(
    node: NodeInfo,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val scene = screen.scene ?: return
    val enabled = !screen.busy && !screen.dirty
    Text(
        "位置身份 ${node.id}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (screen.dirty) {
        Text(
            "先保存或放弃草稿，再调整画布结构。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    val timeline = scene.canvases.single { it.id == scene.canvas }.narrative == Narrative.TIMELINE
    GeometrySettings(node, scene, busy = !enabled, controller = controller)
    if (!timeline) {
        MindmapActions(node, scene, enabled, controller, dialog)
    } else {
        TimelineInspectorActions(node, scene, enabled, controller, dialog)
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        OutlinedButton(onClick = { dialog(DialogRequest.Target(node.id)) }, enabled = enabled) {
            Text("建立普通关联")
        }
        OutlinedButton(
            onClick = {
                controller.graph(
                    listOf(
                        GraphAction.Layout(listOf(LayoutNode(node.id, node.point, !node.pinned)))
                    )
                )
            },
            enabled = enabled,
        ) {
            val pinLabel =
                when {
                    timeline && node.pinned -> "解锁拖动"
                    timeline -> "锁定拖动"
                    node.pinned -> "解锁位置"
                    else -> "固定当前位置"
                }
            Text(pinLabel)
        }
    }
    Relations(node, scene, enabled, controller)
    SubcanvasActions(node, enabled, controller, dialog)
}

@Composable
private fun TimelineInspectorActions(
    node: NodeInfo,
    scene: Scene,
    enabled: Boolean,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val multitrack = (scene.graphSchema ?: 1) >= 3
    val freeChild = multitrack && node.parent != null
    val dateText = node.event?.let { "${it.day} ${it.time ?: "全天"}".trim() } ?: "未设日期"
    val trackId = node.derivedTrack ?: node.track
    val trackName = scene.tracks.find { it.id == trackId }?.name
    if (multitrack) {
        val role = if (freeChild) "自由子事件" else "主事件"
        Text(if (trackName != null) "$role · 轨道 $trackName" else role)
        Text(if (freeChild) dateText else "$dateText · 顺序 ${node.order}")
        val motion = LocalCanvasMotion.current
        ScheduleStatusChips(node.schedule ?: ScheduleStatus.NORMAL, enabled) { status ->
            motion.armScheduleCompletion(scene, node.id, status)
            controller.setOccurrenceSchedule(node.id, status)
        }
    } else {
        Text("$dateText · 顺序 ${node.order}")
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        OutlinedButton(onClick = { dialog(DialogRequest.Event(node)) }, enabled = enabled) {
            Text(if (freeChild) "修改自由子事件日期" else "修改日期与顺序")
        }
        if (multitrack) {
            OutlinedButton(onClick = { dialog(DialogRequest.Module(node.id)) }, enabled = enabled) {
                Text("添加自由子事件")
            }
            OutlinedButton(
                onClick = { dialog(DialogRequest.Module(node.id, true)) },
                enabled = enabled,
            ) {
                Text("引用为自由子事件")
            }
            TimelineCollapseButton(node, scene, enabled, controller)
        }
    }
}

@Composable
private fun TimelineCollapseButton(
    node: NodeInfo,
    scene: Scene,
    enabled: Boolean,
    controller: WorkspaceController,
) {
    if (node.collapsed || scene.nodes.any { it.parent == node.id }) {
        val motion = LocalCanvasMotion.current
        OutlinedButton(
            onClick = {
                motion.extras.armToggleCollapse(scene, node.id)
                controller.toggleBranch(node)
            },
            enabled = enabled,
        ) {
            Text(if (node.collapsed) "展开子事件（${node.hiddenDescendants}）" else "折叠子事件")
        }
    }
}

@Composable
private fun MindmapActions(
    node: NodeInfo,
    scene: Scene,
    enabled: Boolean,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val motion = LocalCanvasMotion.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        OutlinedButton(onClick = { dialog(DialogRequest.Module(node.id)) }, enabled = enabled) {
            Text("添加分支")
        }
        OutlinedButton(
            onClick = {
                motion.extras.armToggleCollapse(scene, node.id)
                controller.toggleBranch(node)
            },
            enabled = enabled,
        ) {
            Text(if (node.collapsed) "展开分支（${node.hiddenDescendants}）" else "折叠分支")
        }
        OutlinedButton(
            onClick = { dialog(DialogRequest.Target(node.id, true)) },
            enabled = enabled,
        ) {
            Text("调整父节点")
        }
    }
}

@Composable
private fun Relations(
    node: NodeInfo,
    scene: Scene,
    enabled: Boolean,
    controller: WorkspaceController,
) {
    scene.relations
        .filter { it.edge.from == node.id || it.edge.to == node.id }
        .forEach { link ->
            val outgoing = link.edge.from == node.id
            val other =
                scene.nodes.single {
                    it.id == if (outgoing) link.edge.to else link.edge.from
                }
            val title = scene.modules[other.module]?.title?.ifBlank { "未命名点" } ?: other.module
            TextButton(
                onClick = { controller.graph(listOf(GraphAction.RemoveRelation(link.id))) },
                enabled = enabled,
            ) {
                Text("移除关联 · ${if (outgoing) "→" else "←"} $title")
            }
        }
}

@Composable
private fun SubcanvasActions(
    node: NodeInfo,
    enabled: Boolean,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        if (node.subcanvas == null) {
            OutlinedButton(onClick = { dialog(DialogRequest.Canvas(node.id)) }, enabled = enabled) {
                Text("创建独立子画布")
            }
        } else {
            ExpressiveButton(
                onClick = { controller.navigate(node.subcanvas) },
                enabled = enabled,
            ) {
                Text("进入子画布")
            }
            OutlinedButton(
                onClick = {
                    controller.graph(
                        listOf(GraphAction.HideEntrance(node.id, !node.hiddenEntrance))
                    )
                },
                enabled = enabled,
            ) {
                Text(if (node.hiddenEntrance) "显示子画布入口" else "隐藏子画布入口")
            }
        }
    }
}
