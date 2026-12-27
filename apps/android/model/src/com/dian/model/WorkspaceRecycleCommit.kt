package com.dian.model

import kotlinx.coroutines.flow.update

internal fun RecycleActionPreview.requiresConfirmation(): Boolean =
    restoration ||
        impact.global ||
        impact.canvases.isNotEmpty() ||
        (!impact.pointOnly && !impact.batch)

fun WorkspaceController.commitRecycleAction() {
    val token = mutable.value.recycleAction?.token ?: return
    work { commitReviewedRecycle(token) }
}

private suspend fun WorkspaceController.commitReviewedRecycle(token: String) {
    val preview = mutable.value.recycleAction?.takeIf { it.token == token } ?: return
    requireRecycleReady()
    commitPreviewedRecycle(preview)
}

internal suspend fun WorkspaceController.commitPreviewedRecycle(preview: RecycleActionPreview) {
    recycleNavigation = currentRecycleNavigation()
    // A durable write can precede a storage/reload failure. Keep layout paused until recovery.
    mutable.update { it.copy(recyclePending = true) }
    val reply = request(WorkspaceCommand.Recycle(RecycleAction.Commit(preview.token)))
    if (committed(reply)) {
        drafts.clear()
        finishRecycleRecovery(recycleNavigation) { screen, _ ->
            screen.copy(
                recycleAction = null,
                trash = null,
                recyclePending = false,
                editor = null,
                draft = null,
                occurrence = null,
                notice =
                    when {
                        preview.restoration -> "已从回收站恢复"
                        preview.impact.relationOnly -> "关系已移入回收站，模块保留"
                        preview.impact.promotedCount > 0 ->
                            "已移入回收站（已提升 ${preview.impact.promotedCount} 个子事件）"
                        else -> "已移入回收站"
                    },
            )
        }
    } else mutable.update { it.copy(recycleAction = null, trash = null) }
}

fun WorkspaceController.closeRecycleAction() {
    mutable.update { if (it.busy) it else it.copy(recycleAction = null) }
}
