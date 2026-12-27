package com.dian.model

fun WorkspaceController.attachExpected(uri: String, expectedWorkspace: String) {
    cancelCanvasAction()
    work {
        if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃当前草稿")
        bindConstrainedWorkspace(uri, expectedWorkspace)
    }
}

internal suspend fun WorkspaceController.bindConstrainedWorkspace(
    uri: String,
    expectedWorkspace: String,
) {
    val constrained =
        repository as? ConstrainedWorkspaceRepository
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "此资源执行器不支持受约束挂载")
    constrained.attachExpected(uri, expectedWorkspace)
    cancelCanvasAction()
    creation.abandon()
    layout.stop()
    recycleNavigation = null
    committedRecycleReview = null
    val previous = mutable.value
    mutable.value =
        WorkspaceScreen(
            viewingKeys = previous.viewingKeys,
            busy = true,
            attached = true,
            treeUri = uri,
            draftCandidates = previous.draftCandidates,
            draftStorageChecked = previous.draftStorageChecked,
            draftRecoveryOpen = previous.draftRecoveryOpen,
            draftPreview = previous.draftPreview,
        )
    when (val recovery = request(WorkspaceCommand.Recover, null)) {
        WorkspaceReply.NoPending,
        is WorkspaceReply.Committed -> load(null)
        is WorkspaceReply.PendingConflict -> committed(recovery)
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "恢复没有返回受检结果")
    }
    drafts.refresh()
    observation.restart(initial = false)
}
