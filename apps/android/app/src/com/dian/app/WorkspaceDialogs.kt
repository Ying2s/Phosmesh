package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.dian.model.EventFields
import com.dian.model.GraphAction
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.createCanvas
import com.dian.model.graph
import com.dian.model.setFreeChildDate
import java.util.UUID

@Composable
fun WorkspaceDialog(
    request: DialogRequest,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    when (request) {
        is DialogRequest.Tag -> TagDefinitionDialog(request.value, controller, close)
        is DialogRequest.Canvas ->
            CanvasDialog(request.owner, close) { title, narrative ->
                controller.createCanvas(title, narrative, request.owner)
                close()
            }
        is DialogRequest.Module -> ModuleDialog(request, screen, controller, close)
        is DialogRequest.Relations -> RelationshipDialog(request, screen, controller, close)
        is DialogRequest.Target -> TargetDialog(request, screen, controller, close)
        is DialogRequest.Event -> EventRequestDialog(request, screen, controller, close)
        is DialogRequest.Rename -> RenameCanvasDialog(request, controller, close)
        DialogRequest.MultitrackUpgrade -> MultitrackUpgradeDialog(controller, close)
        DialogRequest.MultitrackSettings -> TimelineSettingsDialog(screen, controller, close)
        DialogRequest.RulerFeedbackSettings -> RulerFeedbackSettingsDialog(screen, close)
        is DialogRequest.TodayEntry ->
            TodayEntryDialog(request.plan, screen.busy, controller, close, screen.scene)
        is DialogRequest.Error ->
            AlertDialog(
                onDismissRequest = close,
                title = { Text("操作未完成") },
                text = { Text(request.message) },
                confirmButton = { TextButton(onClick = close) { Text("关闭") } },
            )
    }
}

@Composable
private fun TimelineSettingsDialog(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    screen.scene?.let { scene ->
        MultitrackTimelineDialog(scene, screen.busy, controller, close)
    } ?: close()
}

@Composable
private fun RulerFeedbackSettingsDialog(screen: WorkspaceScreen, close: () -> Unit) {
    val activeCanvas = screen.scene?.let { sc -> sc.canvases.find { it.id == sc.canvas } }
    RulerFeedbackDialog(
        showSoundToggle = activeCanvas?.narrative == Narrative.TIMELINE,
        close = close,
    )
}

@Composable
private fun EventRequestDialog(
    request: DialogRequest.Event,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val scene = screen.scene
    val timeline = scene?.canvases?.find { it.id == scene.canvas }?.narrative == Narrative.TIMELINE
    val freeChild = (scene?.graphSchema ?: 1) >= 3 && timeline && request.node.parent != null
    val onClear: (() -> Unit)? =
        if (freeChild) {
            {
                controller.setFreeChildDate(request.node.id, null)
                close()
            }
        } else null
    EventDialog(request.node, freeChild, close, onClear) { day, time ->
        if (freeChild) controller.setFreeChildDate(request.node.id, EventFields(day, time))
        else
            controller.graph(
                listOf(GraphAction.SetEventDate(request.node.id, EventFields(day, time)))
            )
        close()
    }
}

@Composable
private fun RenameCanvasDialog(
    request: DialogRequest.Rename,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    var title by remember { mutableStateOf(request.canvas.title) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("画布名称") },
        text = {
            OutlinedTextField(
                title,
                { title = it },
                label = { Text("名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    controller.graph(listOf(GraphAction.RenameCanvas(request.canvas.id, title)))
                    close()
                }
            ) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun CanvasDialog(owner: String?, close: () -> Unit, complete: (String, Narrative) -> Unit) {
    var title by remember { mutableStateOf("") }
    var narrative by remember { mutableStateOf(Narrative.MINDMAP) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (owner == null) "新建画布" else "创建独立子画布") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.medium)) {
                OutlinedTextField(
                    title,
                    { title = it },
                    label = { Text("画布名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                    Narrative.entries.forEach { value ->
                        val mindmap = value == Narrative.MINDMAP
                        FilterChip(
                            selected = narrative == value,
                            onClick = { narrative = value },
                            leadingIcon = {
                                Icon(
                                    if (mindmap) AppIcons.Mindmap else AppIcons.Timeline,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = { Text(if (mindmap) "发散导图" else "时间线") },
                        )
                    }
                }
                if (owner != null) {
                    Text(
                        "子画布只属于当前画布位置，不影响模块在其他位置的子画布。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { complete(title, narrative) }, enabled = title.isNotBlank()) {
                Text("创建")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

private val TARGET_LIST_MAX_HEIGHT = 280.dp

@Composable
private fun TargetDialog(
    request: DialogRequest.Target,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val scene = screen.scene ?: return
    var query by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (request.reparent) "调整父节点" else "建立普通关联") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                OutlinedTextField(
                    query,
                    { query = it },
                    label = { Text("筛选目标节点") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TargetCandidateList(request, scene, query, controller, close)
                Text(
                    "父子关系不能成环，保存时会自动校验结构。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun TargetCandidateList(
    request: DialogRequest.Target,
    scene: com.dian.model.Scene,
    query: String,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val candidates =
        remember(scene.nodes, scene.modules, request.from, query) {
            scene.nodes.filter { node ->
                node.id != request.from &&
                    (query.isBlank() ||
                        (scene.modules[node.module]?.title ?: node.module).contains(
                            query,
                            ignoreCase = true,
                        ))
            }
        }
    val motion = LocalCanvasMotion.current
    LazyColumn(
        Modifier.heightIn(max = TARGET_LIST_MAX_HEIGHT).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        if (request.reparent) {
            item {
                Surface(
                    onClick = {
                        controller.graph(listOf(GraphAction.Reparent(request.from, null)))
                        close()
                    },
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text("移为根节点", Modifier.fillMaxWidth().padding(AppSpace.small))
                }
            }
        }
        items(candidates, key = { it.id }) { node ->
            val module = scene.modules[node.module]
            TargetRow(
                module?.color ?: "#8BB8A8",
                module?.title?.ifBlank { "未命名点" } ?: "缺失模块 ${node.module}",
            ) {
                if (!request.reparent) motion.extras.armEdgeLink(scene)
                val edit =
                    if (request.reparent) GraphAction.Reparent(request.from, node.id)
                    else GraphAction.Relation(UUID.randomUUID().toString(), request.from, node.id)
                controller.graph(listOf(edit))
                close()
            }
        }
    }
}

@Composable
private fun TargetRow(color: String, title: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ColorSwatchDot(color, size = 14.dp)
            Spacer(Modifier.width(AppSpace.small))
            Text(title)
        }
    }
}

@Composable
private fun EventDialog(
    node: NodeInfo,
    freeChild: Boolean,
    close: () -> Unit,
    onClear: (() -> Unit)?,
    complete: (String, String?) -> Unit,
) {
    var day by remember {
        mutableStateOf(node.event?.day ?: java.time.LocalDate.now().toString())
    }
    var time by remember { mutableStateOf(node.event?.time ?: "") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (freeChild) "自由子事件日期" else "事件日期与顺序") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                EventFieldsEditor(day, time, node.order) { d, t, _ ->
                    day = d
                    time = t
                }
                if (onClear != null && node.event != null) {
                    TextButton(onClick = onClear) { Text("清除日期（设为无日期）") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { complete(day, time.ifBlank { null }) }) {
                Text(if (freeChild) "保存日期" else "保存并重排")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
