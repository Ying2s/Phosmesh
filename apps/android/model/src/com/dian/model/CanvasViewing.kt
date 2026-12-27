package com.dian.model

import kotlinx.coroutines.flow.update

/** Length prefix keeps workspace and canvas identities distinct even with separators. */
internal val Scene.viewKey: String?
    get() = canvas?.let { "${workspace.length}:$workspace$it" }

fun WorkspaceController.restoreViewing(keys: Set<String>) {
    check(mutable.value.scene == null)
    mutable.update { it.copy(viewingKeys = keys.toSet()) }
}

fun WorkspaceController.toggleViewing(save: (Set<String>) -> Boolean) {
    val screen = mutable.value
    val key = screen.scene?.viewKey ?: return
    val pending = screen.creationFailure != null || screen.review != null
    if (screen.busy || screen.recycleOverlay || pending) {
        mutable.update { it.copy(notice = "请先完成当前操作再切换查看模式") }
        return
    }
    val keys = if (screen.viewing) screen.viewingKeys - key else screen.viewingKeys + key
    if (!save(keys)) {
        mutable.update { it.copy(notice = "无法保存查看模式，已保留原设置") }
    } else {
        layout.stop()
        cancelCanvasAction()
        mutable.update { it.copy(viewingKeys = keys, activeTool = null, notice = null) }
    }
}

internal fun WorkspaceScreen.checkViewAccess(command: WorkspaceCommand) {
    if (!viewing) return
    when (command) {
        is WorkspaceCommand.Graph,
        is WorkspaceCommand.Points,
        is WorkspaceCommand.CreateModule,
        is WorkspaceCommand.History,
        is WorkspaceCommand.UpgradeGeometry,
        is WorkspaceCommand.UpgradeRelations,
        is WorkspaceCommand.UpgradeLines,
        is WorkspaceCommand.UpgradeMultitrack,
        is WorkspaceCommand.Recycle -> throw WorkspaceFailure(FailureKind.INPUT, "查看模式已锁定画布，请先退出查看")
        else -> Unit
    }
}
