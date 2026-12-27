package com.dian.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasInfo
import com.dian.model.LayoutPoint
import com.dian.model.Narrative
import com.dian.model.Scene
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.cancelGroupMove
import com.dian.model.confirmGroupReference
import com.dian.model.displayGeometry
import com.dian.model.isCanvasViewing
import com.dian.model.moveSelected
import com.dian.model.prepareGroupMove
import com.dian.model.prepareGroupReference
import com.dian.model.referenceSelectionTo
import com.dian.model.supportsSharedRelations

private const val GHOST_ALPHA = 0.18f

@Composable
internal fun MoveSelectionButton(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    enabled: Boolean,
) {
    val scene = screen.scene
    val currentCanvas =
        scene?.canvases?.firstOrNull {
            it.id == scene.canvas && it.narrative == Narrative.MINDMAP
        }
    if (scene == null || currentCanvas == null || screen.activeTool != null) return
    val ready = enabled && !screen.dirty && !screen.interaction.boxSelection.isNullOrEmpty()
    var chooserOpen by
        remember(scene.token, screen.interaction.boxSelection) { mutableStateOf(false) }
    ToolbarIconAction(CanvasIcons.Browse, "移动", enabled = ready) {
        controller.prepareGroupMove()
    }
    ToolbarIconAction(CanvasIcons.ReferenceNode, "引用", enabled = ready) {
        if (scene.canvases.size <= 1) controller.prepareGroupReference() else chooserOpen = true
    }
    if (chooserOpen) {
        CrossCanvasReferenceDialog(
            scene = scene,
            current = currentCanvas,
            isViewing = screen::isCanvasViewing,
            onReferenceCurrent = {
                chooserOpen = false
                controller.prepareGroupReference()
            },
            onReferenceOther = { destinationId ->
                chooserOpen = false
                controller.referenceSelectionTo(scene.token, destinationId)
            },
            onDismiss = { chooserOpen = false },
        )
    }
}

@Composable
private fun CrossCanvasReferenceDialog(
    scene: Scene,
    current: CanvasInfo,
    isViewing: (String) -> Boolean,
    onReferenceCurrent: () -> Unit,
    onReferenceOther: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val others =
        remember(scene.canvases, current.id) { scene.canvases.filter { it.id != current.id } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择引用目标导图") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Surface(
                        onClick = onReferenceCurrent,
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                "引用到当前导图 · ${current.title}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "在本画布点选新位置放置共享引用，原节点保留不动",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                if (!scene.supportsSharedRelations) {
                    item {
                        Text(
                            "跨导图引用需工作区为共享关系格式（格式 6 或 7）以保留内部关系；请先在选线「名称」或连线语义类型中完成升级。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                items(others, key = { it.id }) { target ->
                    val inViewing = isViewing(target.id)
                    ReferenceDestinationRow(
                        target = target,
                        supportsShared = scene.supportsSharedRelations,
                        inViewing = inViewing,
                        onChoose = { onReferenceOther(target.id) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ReferenceDestinationRow(
    target: CanvasInfo,
    supportsShared: Boolean,
    inViewing: Boolean,
    onChoose: () -> Unit,
) {
    val reason =
        when {
            target.narrative != Narrative.MINDMAP -> "时间线画布需指定轨道与日期，不支持跨板导图选区引用"
            !supportsShared -> "需先升级工作区共享关系格式（格式 6/7）"
            inViewing -> "目标画布处于查看模式，请先退出其查看模式"
            else -> null
        }
    val enabled = reason == null
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .then(if (enabled) Modifier.clickable(onClick = onChoose) else Modifier)
                .padding(vertical = 6.dp, horizontal = 4.dp)
    ) {
        Text(
            text = target.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
        )
        Text(
            text = reason ?: "发散导图 · 点击前往选择落点并预览虚影",
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) colors.primary else colors.onSurfaceVariant,
        )
    }
}

@Composable
internal fun GroupPlacementBar(screen: WorkspaceScreen, controller: WorkspaceController) {
    val placement = screen.interaction.placement ?: return
    val delta = placement.delta
    val action = if (placement.reference) "引用" else "移动"
    val count =
        placement.sourceNodes.size.takeIf { it > 0 }
            ?: screen.interaction.boxSelection.orEmpty().size
    BackHandler(onBack = controller::cancelGroupMove)
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = controller::cancelGroupMove, enabled = !screen.busy) {
                Text("取消$action")
            }
            Text(if (delta == null) placement.rejection ?: "平移画布，轻点落点" else "$action $count 个点")
            TextButton(
                onClick = {
                    if (placement.reference) controller.confirmGroupReference(placement)
                    else delta?.let { controller.moveSelected(it, placement.token) }
                },
                enabled = delta != null && !screen.busy,
            ) {
                Text("确认$action")
            }
        }
    }
}

@Composable
internal fun GroupPlacementGhost(screen: WorkspaceScreen, viewport: BoardViewport) {
    val delta = screen.interaction.placement?.delta ?: return
    val selected = screen.interaction.boxSelection.orEmpty()
    val targets =
        screen.interaction.placement?.sourceNodes.orEmpty().ifEmpty {
            screen.scene?.nodes.orEmpty().filter { it.id in selected }
        }
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        val scale = viewport.density * viewport.zoom
        val outline = Stroke(2.dp.toPx())
        for (node in targets) {
            val origin =
                viewport.project(LayoutPoint(node.point.x + delta.x, node.point.y + delta.y))
            val rect =
                Size(
                    node.displayGeometry.width.toFloat() * scale,
                    node.displayGeometry.height.toFloat() * scale,
                )
            drawRect(color, origin, rect, alpha = GHOST_ALPHA)
            drawRect(color, origin, rect, style = outline)
        }
    }
}
