package com.dian.app

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.Narrative
import com.dian.model.NodeGeometry
import com.dian.model.NodeInfo
import com.dian.model.NodeShape
import com.dian.model.Scene
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.colorNode
import com.dian.model.edit
import com.dian.model.isMindmap
import com.dian.model.loadPreviews
import com.dian.model.navigate
import com.dian.model.previewRemoval
import com.dian.model.quickEdit
import com.dian.model.resizeNode
import com.dian.model.selectNode
import com.dian.model.setOccurrenceSchedule
import com.dian.model.upgradeGeometry
import kotlin.math.abs

private const val INSPECTOR_ALPHA = 0.97f
private const val INSPECTOR_DRAG_RESISTANCE = 0.68f
private const val INSPECTOR_LIFT_SCALE_GAIN = 0.025f
private const val SIZE_MATCH_EPSILON = 1.0
private const val INSPECTOR_PREVIEW_LINES = 5
private val DEFAULT_INSPECTOR_MAX_HEIGHT = 380.dp
private val QUICK_SIZES = listOf(96.0, 160.0, 240.0)
private val QUICK_SIZE_LABELS = listOf("小", "中", "大")

@Composable
private fun Modifier.smoothInspectorLift(dragOffset: Float): Modifier {
    val maxLiftPx = with(LocalDensity.current) { 56.dp.toPx() }
    val targetLift = (dragOffset * INSPECTOR_DRAG_RESISTANCE).coerceIn(-maxLiftPx, 0f)
    val smoothLift by
        animateFloatAsState(
            targetValue = targetLift,
            animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
            label = "inspectorLift",
        )
    val liftScale = 1f + (-smoothLift / maxLiftPx).coerceIn(0f, 1f) * INSPECTOR_LIFT_SCALE_GAIN
    return graphicsLayer {
        translationY = smoothLift
        scaleX = liftScale
        scaleY = liftScale
    }
}

@Composable
internal fun NodeQuickDetails(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    modifier: Modifier = Modifier,
    maxHeight: Dp = DEFAULT_INSPECTOR_MAX_HEIGHT,
    dialog: (DialogRequest) -> Unit = {},
    onRequestAppointmentToggle: (NodeInfo, String) -> Unit = { _, _ -> },
) {
    val scene = screen.scene ?: return
    val node = scene.nodes.firstOrNull { it.id == screen.selectedNode } ?: return
    var deleting by remember(node.id) { mutableStateOf(false) }
    var dragOffset by remember(node.id) { mutableFloatStateOf(0f) }
    val module = scene.modules[node.module]
    val moduleColor = module?.color ?: "#8BB8A8"
    Surface(
        modifier =
            modifier.heightIn(max = maxHeight).smoothInspectorLift(dragOffset).blockBoardTouch(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = INSPECTOR_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 8.dp,
    ) {
        Column {
            SheetDragHandleBar(
                description = "上拉展开快捷编辑",
                hint = null,
                enabled = !screen.busy && !screen.viewing,
                upwardTrigger = true,
                onDragOffset = { dragOffset = it },
                onTrigger = { controller.quickEdit(node.module, node.id) },
            )
            Column(
                Modifier.weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = AppSpace.medium,
                        end = AppSpace.medium,
                        bottom = AppSpace.tiny,
                    ),
                verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            ) {
                val moduleTitle = module?.title?.ifBlank { "未命名点" } ?: "缺失模块"
                InspectorHeader(node, screen, moduleColor, controller, dialog)
                InspectorBodyPreview(node, scene, screen, controller)
                if (!screen.viewing) {
                    ScheduleQuickRow(
                        node,
                        moduleTitle,
                        screen,
                        controller,
                        onRequestAppointmentToggle,
                    )
                    HorizontalDivider()
                    QuickDetailsStyleRow(node, moduleColor, screen.busy, controller) {
                        deleting = true
                    }
                }
            }
        }
    }
    if (deleting) DeleteScope(node, controller) { deleting = false }
}

@Composable
private fun QuickDetailsStyleRow(
    node: NodeInfo,
    moduleColor: String,
    busy: Boolean,
    controller: WorkspaceController,
    onDelete: () -> Unit,
) {
    var coloring by remember(node.id) { mutableStateOf(false) }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        ColorPickerRow(moduleColor, "颜色", !busy) { coloring = true }
        TextButton(onClick = onDelete, enabled = !busy) {
            Icon(AppIcons.Trash, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(AppSpace.tiny))
            Text("删除…", color = MaterialTheme.colorScheme.error)
        }
    }
    if (coloring) {
        ColorPicker(moduleColor, { coloring = false }) { color ->
            controller.colorNode(node.module, color)
            coloring = false
        }
    }
}

@Composable
private fun InspectorHeader(
    node: NodeInfo,
    screen: WorkspaceScreen,
    color: String,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val scene = screen.scene ?: return
    val title = scene.modules[node.module]?.title
    Column(verticalArrangement = Arrangement.spacedBy(AppSpace.tiny)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            ColorSwatchDot(color, size = 18.dp)
            Text(
                title?.ifBlank { "未命名点" } ?: "缺失模块",
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                onClick = { controller.selectNode(null) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text("收起")
            }
        }
        InspectorActionRow(node, scene, screen, controller, dialog)
    }
}

@Composable
private fun InspectorActionRow(
    node: NodeInfo,
    scene: Scene,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val multitrackTimeline =
        (scene.graphSchema ?: 1) >= 3 &&
            scene.canvases.find { it.id == scene.canvas }?.narrative == Narrative.TIMELINE
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        FilledTonalButton(
            onClick = { controller.edit(node.module, node.id) },
            enabled = !screen.busy,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Icon(AppIcons.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(AppSpace.tiny))
            Text("编辑")
        }
        if (screen.viewing || !scene.isMindmap) {
            TextButton(
                onClick = { dialog(DialogRequest.Relations(scene.token, node.id)) },
                enabled = !screen.busy && !screen.reconciliationBlocked,
            ) {
                Text("关系图谱")
            }
        }
        if (multitrackTimeline && !screen.viewing) {
            TextButton(
                onClick = { dialog(DialogRequest.Module(node.id)) },
                enabled = !screen.busy,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("添加子事件")
            }
        }
        node.subcanvas?.let { childCanvas ->
            FilledTonalButton(
                onClick = { controller.navigate(childCanvas) },
                enabled = !screen.busy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Icon(
                    CanvasIcons.SubcanvasLayer,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(AppSpace.tiny))
                Text("进入子画布")
            }
        }
        if (node.pinned) {
            val timeline =
                scene.canvases.find { it.id == scene.canvas }?.narrative == Narrative.TIMELINE
            StatusPill(if (timeline) "已锁定拖动" else "已固定", AppIcons.Pin)
        }
    }
}

@Composable
private fun InspectorBodyPreview(
    node: NodeInfo,
    scene: Scene,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
) {
    val preview = scene.previews[node.module]
    val title = scene.modules[node.module]?.title.orEmpty()
    val mediaHost = LocalMediaHost.current
    val previewBackground = MaterialTheme.colorScheme.surfaceContainerLow
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = previewBackground,
    ) {
        if (preview?.status == "ready") {
            val hasText = preview.blocks.isNotEmpty() || !preview.text.isNullOrBlank()
            val hasMedia =
                preview.media.thumbnails.isNotEmpty() ||
                    preview.media.videoTargets.isNotEmpty() ||
                    preview.media.audioTargets.isNotEmpty()
            Column(Modifier.padding(AppSpace.small), Arrangement.spacedBy(AppSpace.small)) {
                if (hasText || !hasMedia) {
                    Box(
                        Modifier.fillMaxWidth().clickable(enabled = !screen.busy) {
                            val path = preview.media.videoTargets.firstOrNull()
                            val start = preview.media.videoStartMs
                            if (path != null && start != null)
                                mediaHost.openVideoTarget(
                                    path,
                                    label = title,
                                    origin = VideoOrigin(node, start),
                                )
                            else if (!screen.viewing) controller.quickEdit(node.module, node.id)
                        }
                    ) {
                        if (hasText) {
                            CardStructuredPreview(
                                preview = preview,
                                tint = previewBackground,
                                ink = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLinesBudget = INSPECTOR_PREVIEW_LINES,
                            )
                        } else {
                            Text(
                                "点击展开快捷编辑",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                InspectorMediaSection(preview.media, title, mediaHost, node)
            }
        } else {
            TextButton(
                onClick = { controller.loadPreviews(listOf(node.module)) },
                enabled = !screen.busy,
            ) {
                Text("加载正文预览")
            }
        }
    }
}

@Composable
internal fun GeometrySettings(
    node: NodeInfo,
    scene: Scene,
    busy: Boolean,
    controller: WorkspaceController,
) {
    var upgrading by remember { mutableStateOf(false) }
    if (scene.graphSchema == 1) {
        FilledTonalButton(
            onClick = { upgrading = true },
            enabled = !busy && scene.unsupportedCoordinates.isEmpty(),
        ) {
            Text("启用形状与尺寸")
        }
    } else {
        val current = node.dimensions
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            NodeShape.entries.forEach { shape ->
                FilterChip(
                    selected = current.shape == shape,
                    onClick = {
                        node.geometry?.let { size ->
                            val next =
                                NodeGeometry(
                                    shape,
                                    size.width,
                                    if (shape == NodeShape.CIRCLE) size.width else size.height,
                                )
                            if (next != current) controller.resizeNode(node.id, next)
                        }
                    },
                    enabled = !busy,
                    leadingIcon = {
                        Icon(
                            shapeIcon(shape),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text(shapeLabel(shape)) },
                )
            }
            QUICK_SIZES.forEachIndexed { index, size ->
                val matched =
                    abs(current.width - size) < SIZE_MATCH_EPSILON &&
                        abs(current.height - size) < SIZE_MATCH_EPSILON
                FilterChip(
                    selected = matched,
                    onClick = {
                        val next =
                            NodeGeometry(node.geometry?.shape ?: NodeShape.CIRCLE, size, size)
                        if (next != current) controller.resizeNode(node.id, next)
                    },
                    enabled = !busy,
                    label = { Text(QUICK_SIZE_LABELS[index]) },
                )
            }
        }
    }
    if (upgrading) GeometryUpgrade(scene, controller) { upgrading = false }
}

private const val SCHEMA_MULTITRACK = 3

@Composable
private fun ScheduleQuickRow(
    node: NodeInfo,
    title: String,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    onRequestAppointmentToggle: (NodeInfo, String) -> Unit,
) {
    val scene = screen.scene ?: return
    val multitrackTimeline =
        (scene.graphSchema ?: 1) >= SCHEMA_MULTITRACK &&
            scene.canvases.find { it.id == scene.canvas }?.narrative == Narrative.TIMELINE
    if (!multitrackTimeline) return
    val current = node.schedule ?: ScheduleStatus.NORMAL
    val motion = LocalCanvasMotion.current
    val appointmentMutatable = canMutateSchedule(screen, requireBrowsingTool = false)
    val visual = scheduleVisual(current)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        StatusPill(visual.fullLabel, visual.icon, visual.containerColor, visual.contentColor)
        when (current) {
            ScheduleStatus.TODO_INCOMPLETE ->
                FilledTonalButton(
                    onClick = {
                        motion.armScheduleCompletion(scene, node.id, ScheduleStatus.TODO_COMPLETE)
                        controller.setOccurrenceSchedule(node.id, ScheduleStatus.TODO_COMPLETE)
                    },
                    enabled = !screen.busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text("标记已完成")
                }
            ScheduleStatus.TODO_COMPLETE ->
                TextButton(
                    onClick = {
                        controller.setOccurrenceSchedule(node.id, ScheduleStatus.TODO_INCOMPLETE)
                    },
                    enabled = !screen.busy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("改回未完成")
                }
            ScheduleStatus.APPOINTMENT_INCOMPLETE ->
                FilledTonalButton(
                    onClick = { onRequestAppointmentToggle(node, title) },
                    enabled = !screen.busy && appointmentMutatable,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text("标记已完成")
                }
            ScheduleStatus.APPOINTMENT_COMPLETE ->
                TextButton(
                    onClick = { onRequestAppointmentToggle(node, title) },
                    enabled = !screen.busy && appointmentMutatable,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("改回未完成")
                }
            ScheduleStatus.NORMAL -> Unit
        }
    }
}

internal fun shapeLabel(shape: NodeShape): String =
    when (shape) {
        NodeShape.CIRCLE -> "圆形"
        NodeShape.ROUNDED_RECTANGLE -> "圆角矩形"
        NodeShape.CAPSULE -> "胶囊"
    }

@Composable
internal fun GeometryUpgrade(scene: Scene, controller: WorkspaceController, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("升级节点几何") },
        text = {
            Text("为工作区所有 ${scene.legacyOccurrences.size} 个位置明确选择中号圆形；原坐标保留。升级经过可恢复事务，原日志和回收档案保留。")
        },
        confirmButton = {
            TextButton(
                onClick = {
                    close()
                    controller.upgradeGeometry()
                }
            ) {
                Text("确认升级")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun DeleteScope(node: NodeInfo, controller: WorkspaceController, close: () -> Unit) {
    val screen = controller.state.collectAsStateWithLifecycle().value
    val motion = LocalCanvasMotion.current
    val runRemoval: (() -> Unit) -> Unit = { action ->
        screen.scene?.let { motion.extras.armRecycleDeletion(it) }
        close()
        action()
    }
    val scheme = MaterialTheme.colorScheme
    val choices =
        listOf(
            Triple("删除模块（所有画布）", scheme.errorContainer to scheme.onErrorContainer) {
                controller.previewRemoval(node.module, true)
            },
            Triple("只删这个点", scheme.surfaceContainerLow to scheme.onSurface) {
                controller.previewRemoval(node.id, false, true)
            },
            Triple("删除整个分支", scheme.errorContainer to scheme.onErrorContainer) {
                controller.previewRemoval(node.id, false)
            },
        )
    AlertDialog(
        onDismissRequest = close,
        title = { Text("删除范围") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                Text("删除模块会回收正文、全部位置及相关关系。只删这个点或删除整个分支仅移除本地位置，正文仍可引用。只删点会保留并重挂普通孩子。")
                choices.forEach { (label, colors, action) ->
                    Surface(
                        onClick = { runRemoval(action) },
                        shape = MaterialTheme.shapes.medium,
                        color = colors.first,
                        contentColor = colors.second,
                    ) {
                        Text(
                            label,
                            Modifier.fillMaxWidth().padding(AppSpace.medium),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
