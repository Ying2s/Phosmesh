package com.dian.model

import kotlinx.coroutines.flow.update

fun WorkspaceController.attach(uri: String, create: Boolean) {
    cancelCanvasAction()
    work {
        if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃当前草稿")
        drafts.clear()
        bindWorkspace(uri, create)
    }
}

internal suspend fun WorkspaceController.bindWorkspace(uri: String, create: Boolean) {
    cancelCanvasAction()
    creation.abandon()
    repository.attach(uri, create)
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
        is WorkspaceReply.PendingConflict -> {
            committed(recovery)
        }
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "恢复没有返回受检结果")
    }
    observation.restart(initial = false)
}

fun WorkspaceController.reauthorize(uri: String) = work {
    if (!mutable.value.attached) throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    mutable.update { it.copy(reauthorizationNeeded = true) }
    val resource =
        repository as? WorkspaceGrantRepository
            ?: throw WorkspaceFailure(FailureKind.STORAGE, "此资源执行器不支持恢复目录授权")
    resource.reauthorize(uri)
    mutable.update {
        it.copy(treeUri = uri, reauthorizationNeeded = false, notice = "目录授权已恢复，未保存修改已保留")
    }
    observation.restart()
}

fun WorkspaceController.navigate(canvas: String?) {
    cancelCanvasAction()
    work {
        if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿")
        drafts.clear()
        val scene = fetchScene(WorkspaceCommand.Navigate(canvas))
        val blocked = mutable.value.reconciliationBlocked
        val refreshSearch =
            applyLoadedScene(scene) { screen, _ ->
                screen.copy(
                    editor = null,
                    draft = null,
                    occurrence = null,
                    reconciliationBlocked = blocked,
                )
            }
        if (refreshSearch) refreshTagSearch()
    }
}

fun WorkspaceController.refresh() {
    cancelCanvasAction()
    work { load(mutable.value.scene?.canvas) }
}

fun WorkspaceController.createCanvas(title: String, narrative: Narrative, owner: String?) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿")
    drafts.clear()
    val canvas = newIdentity()
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val multitrack = !scene.graphPresent || (scene.graphSchema ?: 1) >= MULTITRACK_SCHEMA
    val direction =
        if (multitrack && narrative == Narrative.TIMELINE) TimelineDirection.VERTICAL else null
    if (
        committed(
            request(
                WorkspaceCommand.Graph(
                    !scene.graphPresent,
                    listOf(GraphAction.CreateCanvas(canvas, title, narrative, owner, direction)),
                    geometryGraph = false,
                    multitrackGraph = !scene.graphPresent,
                )
            )
        )
    ) {
        mutable.update { it.copy(editor = null, draft = null, occurrence = null) }
        load(canvas)
    }
}

private const val MULTITRACK_SCHEMA = 3

fun WorkspaceController.graph(edits: List<GraphAction>) = work {
    val canvas = mutable.value.scene?.canvas
    if (committed(request(WorkspaceCommand.Graph(false, edits)))) load(canvas)
}

fun WorkspaceController.recover() = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿，再处理待恢复事务")
    drafts.clear()
    val wasPending = mutable.value.recyclePending
    val currentNav = currentRecycleNavigation()
    when (val reply = request(WorkspaceCommand.Recover)) {
        WorkspaceReply.NoPending ->
            if (wasPending) {
                finishRecycleRecovery(recycleNavigation) { screen, _ ->
                    screen.copy(
                        notice = "没有待恢复事务",
                        recyclePending = false,
                        recycleReview = null,
                        recycleAction = null,
                        trash = null,
                        editor = null,
                        draft = null,
                        occurrence = null,
                    )
                }
            } else mutable.update { it.copy(notice = "没有待恢复事务") }
        else -> {
            val recycled =
                (reply as? WorkspaceReply.PendingConflict)?.target == "recycle" ||
                    (reply is WorkspaceReply.Committed && reply.target == "recycle") ||
                    reply is WorkspaceReply.RecycleReviewed
            if (recycled) {
                recycleNavigation = recycleNavigation ?: currentNav
                mutable.update { it.copy(recyclePending = true) }
            }
            if (committed(reply)) {
                if (reply is WorkspaceReply.Committed && reply.target == "recycle") {
                    finishRecycleRecovery(recycleNavigation) { screen, _ ->
                        screen.copy(
                            recyclePending = false,
                            recycleReview = null,
                            recycleAction = null,
                            trash = null,
                            editor = null,
                            draft = null,
                            occurrence = null,
                        )
                    }
                } else {
                    load(mutable.value.scene?.canvas)
                }
            }
        }
    }
}

fun WorkspaceController.resolve(local: Boolean) = work {
    val current = mutable.value
    val review = current.review ?: throw WorkspaceFailure(FailureKind.INPUT, "没有冲突预览")
    if (committed(request(WorkspaceCommand.Resolve(review.token, local)))) {
        val draft = current.draft
        val documentReview = review.target == "edit" || review.target == "document"
        if (documentReview && current.quickOccurrenceEdits != null && draft != null) {
            mutable.update {
                it.copy(
                    review = null,
                    editor = draft,
                    quickDocumentRefreshPending = true,
                    notice = "文档冲突已处理，位置修改尚未保存",
                )
            }
            refreshQuickDocument(draft.module, retainGraphGuard = true)
            return@work
        }
        drafts.clear()
        mutable.update {
            it.copy(
                review = null,
                editor = null,
                draft = null,
                occurrence = null,
                quickOccurrenceEdits = null,
                quickDocumentRefreshPending = false,
            )
        }
        load(mutable.value.scene?.canvas)
    }
}

fun WorkspaceController.reviewAgain() = work {
    val target = mutable.value.review?.target ?: throw WorkspaceFailure(FailureKind.INPUT, "没有冲突预览")
    if (target == "edit") throw WorkspaceFailure(FailureKind.INPUT, "请重新保存草稿，以复核最新外部版本")
    acceptReview(
        request(
            if (target == "graph") WorkspaceCommand.ReviewGraph else WorkspaceCommand.ReviewDocument
        )
    )
}

fun WorkspaceController.closeReview() {
    mutable.update { it.copy(review = null) }
}
