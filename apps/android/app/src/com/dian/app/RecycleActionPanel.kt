package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.dian.model.CanvasTool
import com.dian.model.RecycleImpact
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeRecycleAction
import com.dian.model.commitRecycleAction
import com.dian.model.previewRemoval

@Composable
internal fun RecycleActionPanel(screen: WorkspaceScreen, controller: WorkspaceController) {
    val preview = screen.recycleAction ?: return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(adaptivePagePadding(maxWidth)),
            verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
        ) {
            Text(
                if (preview.restoration) "确认恢复影响" else "确认移除影响",
                style = MaterialTheme.typography.headlineSmall,
            )
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                SectionCard("影响范围") { RecycleImpactText(preview.impact, preview.restoration) }
                if (preview.contentPaths.isNotEmpty() || preview.destinations.isNotEmpty()) {
                    SectionCard("目标位置") {
                        preview.contentPaths.forEach { Text("恢复正文至：$it") }
                        preview.destinations.forEachIndexed { index, destination ->
                            Text(
                                "分支 ${index + 1} → ${destination.canvasTitle}" +
                                    (destination.parent?.let { " · 父位置 $it" } ?: " · 根部")
                            )
                        }
                    }
                }
                Text(
                    "确认时会复核已查看的版本；外部发生变化时将保留现场并显示冲突。历史归档将保留。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                val canvasMotion = LocalCanvasMotion.current
                CompactPrimaryButton(
                    onClick = {
                        if (!preview.restoration) {
                            screen.scene?.let { canvasMotion.extras.armRecycleDeletion(it) }
                        }
                        controller.commitRecycleAction()
                    },
                    enabled = !screen.busy && !screen.recyclePending,
                ) {
                    Text(if (preview.restoration) "确认恢复" else "确认移入回收站")
                }
                LocalRemovalOption(screen, controller)
                TextButton(onClick = controller::closeRecycleAction, enabled = !screen.busy) {
                    Text("取消，返回")
                }
            }
        }
    }
}

@Composable
internal fun RecycleImpactText(impact: RecycleImpact, restoration: Boolean) {
    if (impact.global) {
        Text("包括 ${impact.archivedRelations} 条共享关系（含隐性关系）")
        val target = impact.modules.singleOrNull { it.id == impact.target }
        Text("目标模块 · ${target?.title?.ifBlank { "未命名点" } ?: impact.target}")
    }
    if (impact.relationOnly) {
        Text(impact.relationName ?: "普通关联", style = MaterialTheme.typography.titleSmall)
        Text("涉及 ${impact.locations.size} 张画布、${impact.relationships.size} 处展示。两端模块和正文保留。")
        impact.locations.forEach { Text("${it.canvasTitle} · ${it.count} 处展示") }
    } else ModuleImpactText(impact, restoration)
}

@Composable
private fun ModuleImpactText(impact: RecycleImpact, restoration: Boolean) {
    Text(
        when {
            impact.global -> "范围：全局模块及所有引用分支"
            impact.batch -> "范围：所选点及其自有子画布；未选普通孩子保留"
            impact.pointOnly -> "范围：只删此点及自有子画布；普通孩子保留"
            else -> "范围：此处及其分支"
        },
        style = MaterialTheme.typography.titleSmall,
    )
    if (impact.batch) {
        Text("已选 ${impact.selectedCount} 个点 · ${impact.distinctModuleCount} 个受影响模块")
        Text(
            "${impact.reparentedCount} 个孩子重挂 · ${impact.parentEdgeCount} 条父子线 · ${impact.timechainCount} 条时间链"
        )
    }
    if (impact.promotedCount > 0) {
        Text("将提升 ${impact.promotedCount} 个自由子事件为主事件")
    }
    Text(
        "${impact.occurrences.size} 个位置 · ${impact.canvases.size} 张子画布 · ${impact.relationships.size} 条关联"
    )
    if (impact.freeLineCount > 0) Text("包含 ${impact.freeLineCount} 条自由线")
    Text(
        if (impact.contentTarget == null) "仅处理画布位置，正文仍可引用。"
        else if (restoration) "恢复已归档的模块正文。" else "目标模块正文将移入回收站；分支中其他模块正文保留。"
    )
    if (impact.sharedModules.isNotEmpty()) Text("${impact.sharedModules.size} 个模块在影响范围外仍有引用。")
    impact.modules.forEach { Text("· ${it.title}") }
    impact.locations.forEach { Text("${it.canvasTitle}：${it.count} 个位置") }
    if (impact.missingModules.isNotEmpty()) Text("${impact.missingModules.size} 个原引用缺少正文，缺失情况将保留。")
}

@Composable
private fun LocalRemovalOption(screen: WorkspaceScreen, controller: WorkspaceController) {
    val preview =
        screen.recycleAction?.takeIf {
            !it.restoration && it.impact.global && screen.activeTool == CanvasTool.DELETE
        } ?: return
    val node =
        screen.scene?.nodes?.singleOrNull {
            it.id == screen.selectedNode && it.module == preview.impact.target
        } ?: return
    TextButton(
        enabled = !screen.busy && !screen.recyclePending,
        onClick = {
            controller.closeRecycleAction()
            controller.previewRemoval(node.id, false, true)
        },
    ) {
        Text("仅移除此处，保留正文")
    }
}
