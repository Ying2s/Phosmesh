package com.dian.model

import kotlinx.coroutines.flow.update

internal suspend fun WorkspaceController.locateTagHitInternal(
    hit: TagHit,
    forceEditor: Boolean,
    scrollIndex: Int,
) {
    val current = mutable.value
    if (current.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或放弃草稿")
    val returnState = captureSearchReturn(current, hit, scrollIndex)
    drafts.requireEditable()
    drafts.clear()
    val target = if (hit.missing) null else hit.paragraph
    val located =
        request(WorkspaceCommand.Tags(TagAction.Locate(hit.module, hit.occurrence, target)))
    val scene =
        (located as? WorkspaceReply.Loaded)?.scene
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "定位没有返回画布")
    val openEditor = forceEditor || hit.occurrence == null
    applyLocatedCanvasState(scene, hit, openEditor, returnState)
    if (openEditor) loadLocatedHitEditor(hit, target, returnState)
}

private fun WorkspaceController.applyLocatedCanvasState(
    scene: Scene,
    hit: TagHit,
    openEditor: Boolean,
    returnState: SearchReturnState?,
) {
    val timelineFocus = locateTimelineFocus(scene, hit.occurrence)
    mutable.update {
        it.copy(
            scene = scene,
            layoutStatus = null,
            timelineFocus = timelineFocus,
            selectedNode = if (!openEditor) hit.occurrence else it.selectedNode,
            activeTool = if (!openEditor) null else it.activeTool,
            editor = null,
            draft = null,
            occurrence = null,
            locatedParagraph = null,
            searchOpen = if (!openEditor) false else it.searchOpen,
            cloudOpen = if (!openEditor) false else it.cloudOpen,
            searchReturn = returnState,
            searchFocusTarget =
                if (!openEditor) (++searchFocusSeq) to checkNotNull(hit.occurrence)
                else it.searchFocusTarget,
        )
    }
}

private suspend fun WorkspaceController.loadLocatedHitEditor(
    hit: TagHit,
    target: String?,
    returnState: SearchReturnState?,
) {
    val reply = request(WorkspaceCommand.Tags(TagAction.EditTarget(hit.module, target)))
    val editor =
        (reply as? WorkspaceReply.Editing)?.editor
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "定位没有返回模块内容")
    mutable.update {
        it.copy(
            editor = editor,
            draft = editor,
            occurrence = hit.occurrence,
            editorPresentation = EditorPresentation.FULL_SCREEN,
            quickOccurrenceEdits = null,
            quickDocumentRefreshPending = false,
            searchOpen = false,
            cloudOpen = false,
            searchReturn = returnState,
            locatedParagraph = hit.paragraph,
        )
    }
}

private fun captureSearchReturn(
    screen: WorkspaceScreen,
    hit: TagHit,
    scrollIndex: Int,
): SearchReturnState? =
    when {
        !screen.searchOpen && screen.searchReturn == null -> null
        !screen.searchOpen && screen.searchReturn != null ->
            screen.searchReturn.copy(
                focusedModule = hit.module,
                focusedOccurrence = hit.occurrence,
                focusedParagraph = hit.paragraph,
            )
        else ->
            SearchReturnState(
                sourceCanvas = screen.scene?.canvas,
                filter = screen.tagFilter,
                searchToken = screen.search?.token,
                loadedCount = screen.search?.hits?.size ?: 0,
                focusedModule = hit.module,
                focusedOccurrence = hit.occurrence,
                focusedParagraph = hit.paragraph,
                scrollIndex = scrollIndex,
            )
    }

private fun WorkspaceController.locateTimelineFocus(
    scene: Scene,
    occurrence: String?,
): TimelineFocusState? {
    val canvasId = scene.canvas
    val timeline =
        canvasId != null &&
            scene.canvases.find { it.id == canvasId }?.narrative == Narrative.TIMELINE
    return canvasId
        ?.takeIf { timeline }
        ?.let { id ->
            TimelineFocusState(
                canvasId = id,
                requestId = mutable.value.timelineFocus?.requestId ?: 0L,
                targetOccurrenceId = null,
                activeOccurrenceId = occurrence,
                explicit = false,
                entryConsumed = true,
            )
        }
}

fun WorkspaceController.returnToSearchResults() = work {
    val current = mutable.value
    if (current.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或放弃草稿")
    val ret = current.searchReturn
    if (ret == null) {
        refreshTagSearch()
        mutable.update { it.copy(searchOpen = true, cloudOpen = false) }
        return@work
    }
    drafts.requireEditable()
    drafts.clear()
    val reusablePage = current.search?.takeIf { it.token == ret.searchToken }
    val needsReload =
        current.scene != null &&
            (current.scene.temporaryFocus != null || current.scene.canvas != ret.sourceCanvas)
    mutable.update {
        it.copy(
            editor = null,
            draft = null,
            occurrence = null,
            locatedParagraph = null,
            search = if (reusablePage != null) null else it.search,
            searchReturn = null,
        )
    }
    if (needsReload) load(ret.sourceCanvas)
    val anchor = SearchRestoreAnchor(ret.focusedModule, ret.focusedOccurrence, ret.focusedParagraph)
    if (reusablePage != null) {
        mutable.update {
            it.copy(
                search = reusablePage,
                tagFilter = ret.filter,
                searchOpen = true,
                cloudOpen = false,
                searchRestoreScroll = ret.scrollIndex,
                searchRestoreAnchor = anchor,
            )
        }
        return@work
    }
    requeryRetainedSearch(ret, anchor)
}

private suspend fun WorkspaceController.requeryRetainedSearch(
    ret: SearchReturnState,
    anchor: SearchRestoreAnchor,
) {
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val scopeCanvas = if (ret.filter.workspace) null else (ret.sourceCanvas ?: scene.canvas)
    var page = queryTagPage(scopeCanvas, ret.filter)
    var pagesFetched = 1
    var keepPaging = true
    while (keepPaging && canContinueSearchPaging(page, ret, pagesFetched)) {
        val nextOffset = checkNotNull(page.next)
        val reply = request(WorkspaceCommand.Tags(TagAction.Page(page.token, nextOffset)))
        val additional = (reply as? WorkspaceReply.TagResults)?.page
        if (additional == null || additional.token != page.token) {
            keepPaging = false
        } else {
            page = additional.copy(hits = page.hits + additional.hits)
            pagesFetched++
        }
    }
    val retained = page.hits.any { it.matchesReturnTarget(ret) }
    mutable.update {
        it.copy(
            search = page,
            tagFilter = ret.filter,
            searchOpen = true,
            cloudOpen = false,
            searchRestoreScroll = ret.scrollIndex,
            searchRestoreAnchor = anchor,
            notice = if (retained) "检索结果已按最新内容更新" else "检索结果已更新，原命中项已变化",
        )
    }
}

fun WorkspaceController.clearTemporaryFocus() = work { load(mutable.value.scene?.canvas) }

private const val MAX_RETURN_PAGES = 24

private fun TagHit.matchesReturnTarget(ret: SearchReturnState): Boolean =
    module == ret.focusedModule &&
        occurrence == ret.focusedOccurrence &&
        paragraph == ret.focusedParagraph

private fun canContinueSearchPaging(
    page: TagSearchPage,
    ret: SearchReturnState,
    pagesFetched: Int,
): Boolean {
    val underCount = page.hits.size < ret.loadedCount
    val missingTarget = page.hits.none { it.matchesReturnTarget(ret) }
    return page.next != null && pagesFetched < MAX_RETURN_PAGES && (underCount || missingTarget)
}
