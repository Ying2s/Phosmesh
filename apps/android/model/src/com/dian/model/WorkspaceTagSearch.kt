package com.dian.model

import kotlinx.coroutines.flow.update

internal suspend fun WorkspaceController.refreshTagSearch() {
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val filter = mutable.value.tagFilter
    val page = queryTagPage(if (filter.workspace) null else scene.canvas, filter)
    mutable.update { it.copy(search = page) }
}

internal suspend fun WorkspaceController.queryTagPage(
    canvas: String?,
    filter: TagFilter,
): TagSearchPage {
    val reply =
        request(
            WorkspaceCommand.Tags(
                TagAction.Query(canvas, filter.selected, filter.union, filter.text)
            )
        )
    return (reply as? WorkspaceReply.TagResults)?.page
        ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回完整检索结果")
}

fun WorkspaceController.openTagCloud() = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或放弃草稿")
    val open = !mutable.value.cloudOpen
    if (open) refreshTagSearch()
    mutable.update { it.copy(cloudOpen = open) }
}

fun WorkspaceController.openTagResults() = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或放弃草稿")
    refreshTagSearch()
    mutable.update {
        it.copy(
            searchOpen = true,
            searchReturn = null,
            searchRestoreScroll = null,
            searchRestoreAnchor = null,
        )
    }
}

fun WorkspaceController.closeTagResults() {
    mutable.update {
        it.copy(
            searchOpen = false,
            searchReturn = null,
            searchRestoreScroll = null,
            searchRestoreAnchor = null,
        )
    }
}

fun WorkspaceController.consumeSearchScroll() {
    mutable.update { it.copy(searchRestoreScroll = null, searchRestoreAnchor = null) }
}

fun WorkspaceController.applyTagSearch(
    text: String,
    workspace: Boolean,
    union: Boolean,
    toggle: String? = null,
) = work {
    val old = mutable.value.tagFilter.selected
    val selected = if (toggle == null) old else if (toggle in old) old - toggle else old + toggle
    val filter = TagFilter(selected, workspace || mutable.value.scene?.canvas == null, union, text)
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val page = queryTagPage(if (filter.workspace) null else scene.canvas, filter)
    mutable.update {
        it.copy(
            tagFilter = filter,
            search = page,
            searchRestoreScroll = null,
            searchRestoreAnchor = null,
        )
    }
}

fun WorkspaceController.moreTagResults() = work {
    val page = mutable.value.search ?: throw WorkspaceFailure(FailureKind.INPUT, "没有检索快照")
    val next = page.next ?: return@work
    val reply = request(WorkspaceCommand.Tags(TagAction.Page(page.token, next)))
    val additional =
        (reply as? WorkspaceReply.TagResults)?.page
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回检索分页")
    if (additional.token != page.token) throw WorkspaceFailure(FailureKind.STALE_SESSION, "检索快照已变化")
    mutable.update { it.copy(search = additional.copy(hits = page.hits + additional.hits)) }
}

fun WorkspaceController.locateTagHit(hit: TagHit, scrollIndex: Int = 0) = work {
    locateTagHitInternal(hit, forceEditor = false, scrollIndex = scrollIndex)
}

fun WorkspaceController.openTagHitEditor(hit: TagHit, scrollIndex: Int = 0) = work {
    locateTagHitInternal(hit, forceEditor = true, scrollIndex = scrollIndex)
}
