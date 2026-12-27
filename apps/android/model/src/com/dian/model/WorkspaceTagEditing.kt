package com.dian.model

import kotlinx.coroutines.flow.update

private fun WorkspaceController.cleanTagEditor(): Editor {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或放弃草稿，再修改标签")
    return mutable.value.editor ?: throw WorkspaceFailure(FailureKind.INPUT, "请先打开模块")
}

private suspend fun WorkspaceController.finishTagEdit(reply: WorkspaceReply, module: String) {
    if (committed(reply)) {
        drafts.clear()
        val hadSearch = mutable.value.search != null
        val focused = mutable.value.scene?.temporaryFocus
        if (focused == null) load(mutable.value.scene?.canvas)
        else {
            val result = request(WorkspaceCommand.Tags(TagAction.Locate(module, focused, null)))
            val scene =
                (result as? WorkspaceReply.Loaded)?.scene
                    ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回定位快照")
            mutable.update {
                it.copy(scene = scene, layoutStatus = null, search = null)
            }
            if (hadSearch) refreshTagSearch()
        }
        val saved = request(WorkspaceCommand.BeginEdit(module))
        val editor =
            (saved as? WorkspaceReply.Editing)?.editor
                ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回已保存标签")
        mutable.update { it.copy(editor = editor, draft = editor, notice = "标签与稳定段落标记已保存") }
    }
}

fun WorkspaceController.setDocumentTag(paragraph: String?, tag: String, attached: Boolean) = work {
    val editor = cleanTagEditor()
    finishTagEdit(
        request(WorkspaceCommand.Tags(TagAction.Attach(editor.token, paragraph, tag, attached))),
        editor.module,
    )
}

fun WorkspaceController.markParagraphs() = work {
    val editor = cleanTagEditor()
    finishTagEdit(
        request(WorkspaceCommand.Tags(TagAction.MarkParagraphs(editor.token))),
        editor.module,
    )
}

fun WorkspaceController.createTag(title: String, color: String) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或放弃草稿")
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    if (
        committed(
            request(
                WorkspaceCommand.Tags(
                    TagAction.Create(newIdentity(), title, color, !scene.graphPresent)
                )
            )
        )
    ) {
        load(scene.canvas)
    }
}

fun WorkspaceController.updateTag(id: String, title: String, color: String) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或放弃草稿")
    if (committed(request(WorkspaceCommand.Tags(TagAction.Update(id, title, color))))) {
        load(mutable.value.scene?.canvas)
    }
}
