package com.dian.model

import kotlinx.coroutines.flow.update

fun WorkspaceScreen.isFullScreenEditor(): Boolean =
    editor != null && editorPresentation == EditorPresentation.FULL_SCREEN

fun WorkspaceScreen.isQuickEditSheet(): Boolean =
    editor != null && editorPresentation == EditorPresentation.QUICK_SHEET

fun WorkspaceController.quickEdit(moduleId: String, occurrenceId: String?) = work {
    val current = mutable.value
    if (current.editor?.module == moduleId) {
        if (
            current.quickOccurrenceEdits != null &&
                occurrenceId != null &&
                occurrenceId != current.occurrence
        ) {
            throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃当前位置修改")
        }
        mutable.update {
            it.copy(
                occurrence = occurrenceId ?: it.occurrence,
                selectedNode = occurrenceId ?: it.selectedNode,
                editorPresentation = EditorPresentation.QUICK_SHEET,
                activeTool = null,
                locatedParagraph = null,
            )
        }
        return@work
    }
    if (current.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃当前编辑")
    drafts.requireEditable()
    drafts.clear()
    val started =
        (request(WorkspaceCommand.BeginEdit(moduleId)) as? WorkspaceReply.Editing)?.editor
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回受检编辑会话")
    mutable.update {
        it.copy(
            editor = started,
            draft = started,
            occurrence = occurrenceId,
            selectedNode = occurrenceId,
            editorPresentation = EditorPresentation.QUICK_SHEET,
            quickOccurrenceEdits = null,
            quickDocumentRefreshPending = false,
            activeTool = null,
            locatedParagraph = null,
        )
    }
}

fun WorkspaceController.expandToFullEditor() {
    mutable.update { screen ->
        if (screen.editor == null) screen
        else screen.copy(editorPresentation = EditorPresentation.FULL_SCREEN, activeTool = null)
    }
}

fun WorkspaceController.closeQuickEdit() = work {
    drafts.clear()
    layout.stop()
    mutable.update {
        it.copy(
            editor = null,
            draft = null,
            occurrence = null,
            selectedNode = null,
            editorPresentation = EditorPresentation.FULL_SCREEN,
            quickOccurrenceEdits = null,
            quickDocumentRefreshPending = false,
            locatedParagraph = null,
            notice = null,
        )
    }
}

fun WorkspaceController.saveQuickEdit() = work {
    if (mutable.value.isQuickEditSheet()) executeQuickSave(fullEditor = false, closeSheet = true)
}

fun WorkspaceController.autoSaveQuickEdit() = work {
    if (mutable.value.isQuickEditSheet()) executeQuickSave(fullEditor = false, closeSheet = false)
}

internal suspend fun WorkspaceController.executeQuickSave(
    fullEditor: Boolean,
    closeSheet: Boolean = !fullEditor,
) {
    val current = mutable.value
    val draft = current.draft
    val editor = current.editor
    if (draft == null || editor == null) throw WorkspaceFailure(FailureKind.INPUT, "没有编辑会话")
    val documentSaved = current.documentDirty || current.quickDocumentRefreshPending
    if (current.documentDirty && !commitQuickDocument(editor, draft, fullEditor, closeSheet)) {
        return
    }
    val occurrenceEdits = current.quickOccurrenceEdits
    if (mutable.value.quickDocumentRefreshPending) {
        refreshQuickDocument(draft.module, retainGraphGuard = occurrenceEdits != null)
    }
    if (occurrenceEdits != null) {
        val occurrence =
            current.occurrence ?: throw WorkspaceFailure(FailureKind.INPUT, "找不到待保存的画布位置")
        if (documentSaved) mutable.update { it.copy(notice = "共享内容已保存，位置修改尚未保存") }
        if (!applyQuickOccurrenceEdits(draft.module, occurrence, occurrenceEdits)) return
    }
    finishQuickSave(fullEditor, closeSheet, documentSaved || occurrenceEdits != null)
}

private suspend fun WorkspaceController.commitQuickDocument(
    editor: Editor,
    draft: Editor,
    fullEditor: Boolean,
    closeSheet: Boolean,
): Boolean {
    val command =
        if (fullEditor) WorkspaceCommand.SaveEdit(draft.token, draft.title, draft.color, draft.body)
        else buildQuickSaveCommand(editor, draft)
    if (!committed(request(command))) return false
    mutable.update {
        it.copy(
            editor = draft,
            quickDocumentRefreshPending = true,
            notice = if (closeSheet || fullEditor) "共享内容已保存，正在重新读取" else null,
        )
    }
    return true
}

internal suspend fun WorkspaceController.refreshQuickDocument(
    moduleId: String,
    retainGraphGuard: Boolean,
) {
    val committedDraft = mutable.value.editor
    // Refresh the saved note without accepting an unseen external graph version.
    load(mutable.value.scene?.canvas, rebind = retainGraphGuard)
    val refreshed =
        (request(WorkspaceCommand.BeginEdit(moduleId)) as? WorkspaceReply.Editing)?.editor
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "保存后没有返回编辑快照")
    val concurrentEdits =
        applySavedEditorSnapshot(
            saved = refreshed,
            committedDraft = committedDraft ?: refreshed,
            notice = null,
            clearRefreshPending = true,
        )
    if (concurrentEdits) drafts.changed() else drafts.clear()
}

private fun WorkspaceController.finishQuickSave(
    fullEditor: Boolean,
    closeSheet: Boolean,
    saved: Boolean,
) {
    val notice =
        when {
            saved && mutable.value.scene?.history?.invalidated == true -> "快捷修改已保存；旧画布历史已因变更停用"
            saved && (closeSheet || fullEditor) -> "快捷修改已保存"
            else -> null
        }
    mutable.update {
        if (!closeSheet) it.copy(notice = notice)
        else
            it.copy(
                editor = null,
                draft = null,
                occurrence = null,
                selectedNode = null,
                editorPresentation = EditorPresentation.FULL_SCREEN,
                locatedParagraph = null,
                notice = notice,
            )
    }
}
