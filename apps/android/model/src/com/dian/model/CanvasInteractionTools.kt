package com.dian.model

import kotlinx.coroutines.flow.update

private const val MULTITRACK_SCHEMA = 3

internal fun WorkspaceController.handleChildTool(id: String, screen: WorkspaceScreen) {
    val scene = screen.scene
    val canvas = scene?.canvases?.find { it.id == scene.canvas }
    if (canvas?.narrative == Narrative.TIMELINE && (scene.graphSchema ?: 1) < MULTITRACK_SCHEMA) {
        mutable.update { it.copy(notice = "多轨时间线需要版本 3 图谱，请先升级") }
        return
    }
    val center = childCenter(screen, id, todayProvider())
    if (center == null) mutable.update { it.copy(notice = "附近没有空位，请移动父节点后重试") }
    else creation.enqueue(center, id)
}

internal fun WorkspaceController.handleDeleteTool(id: String, screen: WorkspaceScreen) {
    val scene = screen.scene ?: return
    val target = scene.nodes.find { it.id == id } ?: return
    val hasChildren = target.collapsed || scene.nodes.any { it.parent == id }
    if (hasChildren || target.module !in scene.modules || target.module in scene.missingModules) {
        mutable.update { it.copy(interaction = it.interaction.copy(deleting = id)) }
    } else {
        previewRemoval(target.module, global = true)
    }
}

internal fun WorkspaceController.handleSubcanvasTool(id: String, screen: WorkspaceScreen) {
    val child = screen.scene?.nodes?.find { it.id == id }?.subcanvas
    if (child != null) navigate(child)
    else mutable.update { it.copy(interaction = it.interaction.copy(extra = CanvasTool.SUBCANVAS)) }
}
