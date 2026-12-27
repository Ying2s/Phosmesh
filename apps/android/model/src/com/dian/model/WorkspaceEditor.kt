package com.dian.model

import kotlinx.coroutines.flow.update

fun WorkspaceController.edit(module: String, occurrence: String?) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃当前编辑")
    drafts.requireEditable()
    drafts.clear()
    val reply = request(WorkspaceCommand.BeginEdit(module))
    val editor =
        (reply as? WorkspaceReply.Editing)?.editor
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回受检编辑会话")
    mutable.update {
        it.copy(
            editor = editor,
            draft = editor,
            occurrence = occurrence,
            editorPresentation = EditorPresentation.FULL_SCREEN,
            quickOccurrenceEdits = null,
            quickDocumentRefreshPending = false,
            locatedParagraph = null,
        )
    }
}

fun WorkspaceController.closeEditor() = work {
    drafts.clear()
    layout.stop()
    mutable.update {
        it.copy(
            editor = null,
            draft = null,
            occurrence = null,
            editorPresentation = EditorPresentation.FULL_SCREEN,
            quickOccurrenceEdits = null,
            quickDocumentRefreshPending = false,
            locatedParagraph = null,
        )
    }
}

fun WorkspaceController.saveEditor() = work {
    if (mutable.value.quickOccurrenceEdits != null || mutable.value.quickDocumentRefreshPending) {
        executeQuickSave(fullEditor = true)
        return@work
    }
    val draft = mutable.value.draft ?: throw WorkspaceFailure(FailureKind.INPUT, "没有编辑会话")
    if (
        committed(
            request(WorkspaceCommand.SaveEdit(draft.token, draft.title, draft.color, draft.body))
        )
    ) {
        load(mutable.value.scene?.canvas)
        val historyInvalidated = mutable.value.scene?.history?.invalidated == true
        val reply = request(WorkspaceCommand.BeginEdit(draft.module))
        val saved =
            (reply as? WorkspaceReply.Editing)?.editor
                ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "保存后没有返回编辑快照")
        val saveNotice = if (historyInvalidated) "共享内容已保存；旧画布历史已因变更停用" else "共享内容已保存，所有位置引用同一模块"
        val concurrentEdits = applySavedEditorSnapshot(saved, draft, saveNotice)
        if (concurrentEdits) drafts.changed() else drafts.clear()
    }
}

internal fun WorkspaceController.applySavedEditorSnapshot(
    saved: Editor,
    committedDraft: Editor,
    notice: String?,
    clearRefreshPending: Boolean = false,
): Boolean {
    var concurrentEdits = false
    mutable.update { current ->
        val latest = current.draft
        val preserved =
            if (latest != null && latest.hasConcurrentEdits(saved, committedDraft)) {
                concurrentEdits = true
                saved.copy(title = latest.title, color = latest.color, body = latest.body)
            } else {
                saved
            }
        current.copy(
            editor = saved,
            draft = preserved,
            quickDocumentRefreshPending =
                if (clearRefreshPending) false else current.quickDocumentRefreshPending,
            notice = notice ?: current.notice,
        )
    }
    return concurrentEdits
}

private fun Editor.hasConcurrentEdits(saved: Editor, committed: Editor): Boolean {
    val contentChanged =
        title != committed.title || color != committed.color || body != committed.body
    return module == saved.module && contentChanged
}
