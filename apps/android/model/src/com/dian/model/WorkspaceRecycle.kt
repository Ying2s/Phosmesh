package com.dian.model

import kotlinx.coroutines.flow.update

fun WorkspaceController.resolveRecycle(completeOriginal: Boolean) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿，再处理回收冲突")
    val review =
        mutable.value.recycleReview ?: throw WorkspaceFailure(FailureKind.INPUT, "没有回收冲突预览")
    if (committedRecycleReview == review.token) {
        throw WorkspaceFailure(FailureKind.PENDING, "回收冲突选择已提交，请先完成恢复检查")
    }
    val reply = request(WorkspaceCommand.ResolveRecycle(review.token, completeOriginal))
    if (committed(reply)) {
        committedRecycleReview = review.token
        drafts.clear()
        finishRecycleRecovery(recycleNavigation) { screen, scene ->
            val invalidated = scene.history.invalidated
            val statusNotice = if (completeOriginal) "原操作已完成" else "已恢复操作前状态"
            val fullNotice = if (invalidated) "$statusNotice；受影响的旧画布历史已停用" else statusNotice
            screen.copy(
                recycleReview = null,
                recycleAction = null,
                trash = null,
                editor = null,
                draft = null,
                occurrence = null,
                recyclePending = false,
                notice = fullNotice,
            )
        }
    } else if (reply is WorkspaceReply.PendingConflict) {
        mutable.update { it.copy(notice = "外部内容再次变化，请重新确认选择") }
    }
}

fun WorkspaceController.reviewRecycleAgain() = work {
    val current = mutable.value.recycleReview
    if (committedRecycleReview != null && current?.token == committedRecycleReview) {
        throw WorkspaceFailure(FailureKind.PENDING, "回收冲突选择已提交，请先完成恢复检查")
    }
    acceptReview(request(WorkspaceCommand.ReviewRecycle))
}

fun WorkspaceController.closeRecycleReview() {
    mutable.update { it.copy(recycleReview = null) }
}

fun WorkspaceController.purgeTrash() = work {
    requireRecycleReady()
    val listing = mutable.value.trash ?: throw WorkspaceFailure(FailureKind.INPUT, "回收站列表未打开")
    if (listing.entries.isEmpty()) {
        throw WorkspaceFailure(FailureKind.INPUT, "回收站已为空")
    }
    val reply = request(WorkspaceCommand.Recycle(RecycleAction.PurgeTrash(listing.token)))
    val receipt =
        (reply as? WorkspaceReply.TrashPurged)?.receipt
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回清空回收站回执")
    drafts.clear()
    load(mutable.value.scene?.canvas)
    val refreshed =
        request(WorkspaceCommand.Recycle(RecycleAction.ListEntries)) as? WorkspaceReply.TrashLoaded
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回更新后的回收列表")
    mutable.update {
        it.copy(
            trash = refreshed.listing,
            recycleAction = null,
            notice = "已永久清空回收站（清理 ${receipt.purgedEntries} 条记录）",
        )
    }
}

internal fun WorkspaceController.currentRecycleNavigation(): RecycleNavigationContext? =
    mutable.value.scene?.let { scene ->
        RecycleNavigationContext(
            workspace = scene.workspace,
            canvas = scene.canvas,
            breadcrumbs = scene.breadcrumbs,
            activeTool = mutable.value.activeTool,
        )
    }

internal suspend fun WorkspaceController.fetchScene(
    command: WorkspaceCommand,
    token: String? = mutable.value.scene?.token,
): Scene {
    val reply = request(command, token)
    return (reply as? WorkspaceReply.Loaded)?.scene
        ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "工作区加载没有返回完整快照")
}

internal suspend fun WorkspaceController.finishRecycleRecovery(
    context: RecycleNavigationContext?,
    extra: (WorkspaceScreen, Scene) -> WorkspaceScreen,
) {
    committedRecycleReview = mutable.value.recycleReview?.token
    val refreshSearch = reloadAfterRecycle(context, extra)
    recycleNavigation = null
    committedRecycleReview = null
    if (refreshSearch) refreshTagSearch()
}

private suspend fun WorkspaceController.reloadAfterRecycle(
    context: RecycleNavigationContext?,
    extra: (WorkspaceScreen, Scene) -> WorkspaceScreen,
): Boolean {
    val snapshot = fetchScene(WorkspaceCommand.Load(null))
    val target = resolveRecycleCanvas(snapshot, context)
    val resolved =
        if (target == null) snapshot
        else {
            val loaded = fetchScene(WorkspaceCommand.Navigate(target), snapshot.token)
            if (snapshot.history.invalidated && !loaded.history.invalidated) {
                loaded.copy(history = loaded.history.copy(invalidated = true))
            } else {
                loaded
            }
        }
    return applyLoadedScene(resolved, context, extra)
}

internal fun WorkspaceController.applyLoadedScene(
    scene: Scene,
    recycleContext: RecycleNavigationContext? = null,
    extra: (WorkspaceScreen, Scene) -> WorkspaceScreen = { screen, _ -> screen },
): Boolean {
    val refreshSearch = mutable.value.search != null && mutable.value.scene?.canvas == scene.canvas
    mutable.update { screen ->
        val changed = screen.scene?.canvas != scene.canvas
        val validSelection =
            if (changed) null
            else screen.selectedNode?.takeIf { id -> scene.nodes.any { it.id == id } }
        val nextTool = resolveLoadedTool(screen, scene, changed, recycleContext)
        val nextInteraction = loadedInteraction(screen, nextTool, changed, recycleContext)
        val nextTimelineFocus =
            resolveLoadedTimelineFocus(
                screen,
                scene,
                changed,
                todayProvider(),
                ::nextFocusRequestId,
            )
        val updated =
            screen.copy(
                scene = scene,
                previousCanvasId = screen.previousFor(scene),
                canvasDeletion = null,
                interaction = nextInteraction,
                selectedNode = validSelection,
                activeTool = nextTool,
                layoutStatus = null,
                search = null,
                cloudOpen = !changed && screen.cloudOpen,
                searchOpen = !changed && screen.searchOpen,
                reconciliationBlocked = false,
                timelineFocus = nextTimelineFocus,
                notice =
                    if (scene.history.invalidated) HISTORY_INVALIDATED_NOTICE else screen.notice,
            )
        extra(updated, scene)
    }
    return refreshSearch
}

internal fun resolveRecycleCanvas(snapshot: Scene, context: RecycleNavigationContext?): String? {
    val surviving =
        if (context != null && snapshot.workspace == context.workspace && snapshot.graphPresent) {
            snapshot.canvases.mapTo(HashSet()) { it.id }
        } else {
            emptySet()
        }
    return (listOfNotNull(context?.canvas) + context?.breadcrumbs.orEmpty().asReversed())
        .firstOrNull { it in surviving }
}
