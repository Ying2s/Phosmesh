package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasHit
import com.dian.model.CanvasTool
import com.dian.model.HitKind
import com.dian.model.Narrative
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.cancelCanvasAction
import com.dian.model.chooseCanvasHit
import com.dian.model.deleteFreeLine
import com.dian.model.disconnect
import com.dian.model.dismissCanvasCandidates
import com.dian.model.keepUnreferencedPoint
import com.dian.model.retryPointCreation
import com.dian.model.selectedAssociation
import com.dian.model.sharedRelation

internal const val ACTION_BAR_ALPHA = 0.95f
private const val LINE_ID_PREFIX_LENGTH = 8
private const val FAILURE_BORDER_ALPHA = 0.4f

@Composable
internal fun CanvasToolActions(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
    onNodeSelected: (String) -> Unit = {},
) {
    ExtraToolDialog(screen, controller, dialog)
    val interaction = screen.interaction
    if (screen.activeTool != CanvasTool.LINK && screen.selectedAssociation() == null) {
        interaction.edge?.let { EdgeDetails(it, screen, controller) }
    }
    if (screen.interaction.lines.upgrade != null) {
        LineUpgradeDialog(screen, controller)
    }
    CreationStatus(screen)
    CreationFailureCard(screen, controller)
    if (interaction.candidates.isNotEmpty()) CandidateDialog(screen, controller, onNodeSelected)
    interaction.deleting?.let { id ->
        screen.scene
            ?.nodes
            ?.find { it.id == id }
            ?.let { node -> DeleteScope(node, controller, controller::cancelCanvasAction) }
    }
    if (interaction.datePoint != null) CreationDateDialog(screen.scene, interaction, controller)
}

@Composable
internal fun FloatingHintPill(text: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = ACTION_BAR_ALPHA),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 2.dp,
    ) {
        Text(
            text,
            Modifier.padding(horizontal = AppSpace.medium, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
    }
}

@Composable
internal fun CreationFailureCard(screen: WorkspaceScreen, controller: WorkspaceController) {
    if (screen.creationFailure == null) return
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        border =
            BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = FAILURE_BORDER_ALPHA)),
        shadowElevation = 2.dp,
    ) {
        Column(
            Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            Text(
                "创建未完成，文件已保留；可重试关联或保留文件并取消",
                style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                TextButton(onClick = controller::retryPointCreation, enabled = !screen.busy) {
                    Text("重试关联")
                }
                TextButton(onClick = controller::keepUnreferencedPoint, enabled = !screen.busy) {
                    Text("保留文件并取消")
                }
            }
        }
    }
}

@Composable
private fun CandidateDialog(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    onNodeSelected: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = controller::dismissCanvasCandidates,
        title = { Text("请选择操作对象") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                Text(
                    if (screen.activeTool == CanvasTool.DELETE) "选择要删除的对象，每次只处理一项"
                    else "命中区域有重叠，尚未执行操作",
                    style = MaterialTheme.typography.bodySmall,
                )
                val motion = LocalCanvasMotion.current
                screen.interaction.candidates.forEachIndexed { index, hit ->
                    Surface(
                        onClick = {
                            if (hit.kind == HitKind.NODE) {
                                armNodeToolMotion(motion, screen, hit.from)
                            }
                            controller.chooseCanvasHit(hit)
                            if (hit.kind == HitKind.NODE && canTriggerSelectionFocus(screen)) {
                                onNodeSelected(hit.from)
                            }
                        },
                        enabled = !screen.busy,
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Text(
                            "${index + 1} · ${hitLabel(hit, screen)}",
                            Modifier.fillMaxWidth()
                                .padding(horizontal = AppSpace.medium, vertical = AppSpace.small),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = controller::dismissCanvasCandidates) { Text("取消") }
        },
    )
}

internal fun hitLabel(hit: CanvasHit, screen: WorkspaceScreen): String {
    if (hit.kind == HitKind.FREE) return "自由线 · ${hit.from.take(LINE_ID_PREFIX_LENGTH)}"
    fun title(id: String): String =
        screen.scene?.let { scene ->
            scene.nodes
                .find { it.id == id }
                ?.let { scene.modules[it.module]?.title?.ifBlank { "未命名点" } }
        } ?: id
    return if (hit.kind == HitKind.NODE) "节点 · ${title(hit.from)}"
    else {
        val kindName =
            when (hit.kind) {
                HitKind.PARENT -> "父子关系"
                HitKind.TIME -> "时间链"
                else -> "关联线"
            }
        val info = screen.scene?.sharedRelation(hit.relation)
        val label = info?.name ?: info?.preset?.label
        val prefix = label?.let { "$it · " }.orEmpty()
        "$prefix$kindName · ${title(hit.from)} → ${title(hit.to)}"
    }
}

@Composable
private fun EdgeDetails(hit: CanvasHit, screen: WorkspaceScreen, controller: WorkspaceController) {
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = ACTION_BAR_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        FlowRow(
            Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
            verticalArrangement = Arrangement.Center,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Text(
                hitLabel(hit, screen),
                Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.labelMedium,
            )
            if (!screen.viewing)
                TextButton(
                    onClick = {
                        if (hit.kind == HitKind.FREE) controller.deleteFreeLine(hit)
                        else controller.disconnect(hit)
                    },
                    enabled = !screen.busy,
                ) {
                    Text(if (hit.kind == HitKind.FREE) "删除自由线" else "断开连线")
                }
            TextButton(onClick = controller::cancelCanvasAction) { Text("收起") }
        }
    }
}

@Composable
private fun CreationStatus(screen: WorkspaceScreen) {
    val active = screen.activeTool
    if (active == CanvasTool.NEW || active == CanvasTool.CHILD) {
        val count = screen.pendingPoints.size + if (screen.creatingPoint == null) 0 else 1
        if (count > 0) FloatingHintPill("待提交 $count")
    }
}

@Composable
private fun ExtraToolDialog(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    LaunchedEffect(screen.interaction.extra, screen.selectedNode) {
        val request = screen.interaction.extra
        val node = screen.selectedNode
        if (request != null && node != null) {
            controller.cancelCanvasAction()
            if (request == CanvasTool.SUBCANVAS) dialog(DialogRequest.Canvas(node))
            else {
                val timeline =
                    screen.scene
                        ?.let { scene -> scene.canvases.find { it.id == scene.canvas } }
                        ?.narrative == com.dian.model.Narrative.TIMELINE
                dialog(DialogRequest.Module(if (timeline) null else node, true))
            }
        }
    }
}
