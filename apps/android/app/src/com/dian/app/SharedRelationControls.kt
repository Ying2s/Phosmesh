package com.dian.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.dian.model.MULTITRACK_GRAPH_SCHEMA
import com.dian.model.RelationEnd
import com.dian.model.Scene
import com.dian.model.SelectedAssociation
import com.dian.model.SharedRelationInfo
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.availableRelations
import com.dian.model.displayTargets
import com.dian.model.previewRelationRemoval
import com.dian.model.renameAssociation
import com.dian.model.sharedRelation
import com.dian.model.showSharedRelation
import com.dian.model.supportsSharedRelations

private const val LOCATION_SUFFIX = 6

@Composable
internal fun RelationNameButton(
    selection: SelectedAssociation,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    enabled: Boolean,
) {
    val scene = screen.scene ?: return
    val info = scene.sharedRelation(selection.hit.relation)
    var open by remember(scene.token, selection.hit) { mutableStateOf(false) }
    ToolbarIconAction(AppIcons.Tag, "名称", enabled = enabled) { open = true }
    if (open)
        RelationNameDialog(scene, info, { open = false }) { name, upgrade ->
            open = false
            controller.renameAssociation(selection, name, upgrade)
        }
}

@Composable
private fun RelationNameDialog(
    scene: Scene,
    info: SharedRelationInfo?,
    dismiss: () -> Unit,
    save: (String, Boolean) -> Unit,
) {
    val original = info?.name.orEmpty()
    var name by remember(original) { mutableStateOf(original) }
    val upgrade = !scene.supportsSharedRelations
    val supported = (scene.graphSchema ?: 0) >= MULTITRACK_GRAPH_SCHEMA
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("关联名称") },
        text = {
            Column {
                if (supported)
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text("名称（可留空）") },
                    )
                val preset = info?.preset
                if (supported && preset != null) {
                    Text(
                        "当前关系类型：${preset.label}（类型与自由名称独立保存）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    when {
                        !supported -> "请先完成节点几何与多轨道升级，再为关系命名。"
                        upgrade -> "将先升级整个工作区的关系格式，保留现有连线和路径。旧版应用将无法打开，升级不能撤销。名称会另行保存，可单独撤销。"
                        else -> "修改将同步到这条关系的 ${info?.displays?.size} 处展示。清空名称会保留关系类型。"
                    }
                )
            }
        },
        confirmButton = {
            if (supported)
                TextButton(
                    enabled = name.trim() != original,
                    onClick = { save(name.trim(), upgrade) },
                ) {
                    Text(if (upgrade) "升级并保存" else "保存名称")
                }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun SharedRelationButton(
    screen: WorkspaceScreen,
    center: RelationEnd,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val scene =
        screen.scene?.takeIf { it.supportsSharedRelations && center.canvas == it.canvas } ?: return
    val relations = remember(scene, center) { scene.availableRelations(center) }
    if (relations.isEmpty()) return
    var open by remember(center, scene.token) { mutableStateOf(false) }
    val editable =
        !screen.busy &&
            !screen.dirty &&
            !screen.reconciliationBlocked &&
            !screen.viewing &&
            screen.editor == null
    TextButton(onClick = { open = true }) { Text("共享关系 · ${relations.size}") }
    if (open)
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("共享关系") },
            text = {
                LazyColumn {
                    items(relations, key = { it.id }) { relation ->
                        SharedRelationRow(scene, center, relation, editable) { target ->
                            open = false
                            close()
                            if (target == null)
                                controller.previewRelationRemoval(scene.token, relation.id)
                            else
                                controller.showSharedRelation(
                                    scene.token,
                                    center,
                                    relation.id,
                                    target,
                                )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("返回图谱") } },
        )
}

@Composable
private fun SharedRelationRow(
    scene: Scene,
    center: RelationEnd,
    relation: SharedRelationInfo,
    editable: Boolean,
    choose: (String?) -> Unit,
) {
    val outgoing = relation.from == center.module
    val other = if (outgoing) relation.to else relation.from
    val title = scene.modules[other]?.title?.ifBlank { "未命名点" } ?: "缺失模块"
    val source = scene.canvases.find { it.id == relation.source }?.title ?: "来源画布已删除"
    val targets = remember(scene, center, relation) { scene.displayTargets(center, relation) }
    val status = if (relation.displays.isEmpty()) "未在画布展示" else "${relation.displays.size} 处展示"
    Column(Modifier.fillMaxWidth().padding(vertical = AppSpace.small)) {
        Text(relation.name ?: "普通关联", style = MaterialTheme.typography.titleMedium)
        Text(if (outgoing) "指向 · $title" else "来自 · $title")
        Text("$source · $status", style = MaterialTheme.typography.bodySmall)
        if (editable) {
            for (node in targets) {
                TextButton(onClick = { choose(node.id) }) {
                    Text("在本画布显示 · ${node.id.takeLast(LOCATION_SUFFIX)}")
                }
            }
            if (targets.isEmpty() && relation.displays.isEmpty()) Text("请先在本画布引用并展开对方模块。")
            TextButton(onClick = { choose(null) }) {
                Text("删除关系", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    HorizontalDivider()
}
