package com.dian.model

import kotlinx.coroutines.flow.update

data class NoteLink(val label: String, val target: NoteLinkTarget)

data class PaperRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init {
        require(left >= 0 && top >= 0 && left < right && top < bottom)
        require(right <= UNITS && bottom <= UNITS)
    }

    companion object {
        const val UNITS = 10_000
    }
}

sealed interface NoteLinkTarget {
    data class Module(val module: String, val paragraph: String?) : NoteLinkTarget

    data class Pdf(val path: String, val page: Int, val region: PaperRegion? = null) :
        NoteLinkTarget

    data class External(val url: String) : NoteLinkTarget

    data class Media(val mediaKind: MediaKind, val target: String) : NoteLinkTarget

    data class Unavailable(val reason: String) : NoteLinkTarget
}

fun WorkspaceController.followModuleLink(target: NoteLinkTarget.Module) =
    locateTagHit(TagHit(target.module, target.paragraph, null, null, emptyList(), null, false))

/** Keep the originating canvas mounted while opening a module or a checked paragraph. */
fun WorkspaceController.openCanvasModuleLink(target: NoteLinkTarget.Module) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或放弃草稿")
    drafts.requireEditable()
    val reply =
        request(WorkspaceCommand.Tags(TagAction.EditTarget(target.module, target.paragraph)))
            as? WorkspaceReply.Editing ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "未返回链接目标")
    drafts.clear()
    mutable.update {
        it.copy(
            editor = reply.editor,
            draft = reply.editor,
            occurrence = null,
            locatedParagraph = target.paragraph,
            editorPresentation = EditorPresentation.FULL_SCREEN,
            quickOccurrenceEdits = null,
            quickDocumentRefreshPending = false,
        )
    }
}
